package ch.uetlib.monitoring.check.suppression;

import static java.util.stream.Collectors.toSet;

import ch.uetlib.monitoring.check.ItemizedStatusCheck;
import ch.uetlib.monitoring.check.StatusCheck;

import jakarta.annotation.PreDestroy;

import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Manages {@link CheckSuppression}s. {@link ch.uetlib.monitoring.check.StatusCheckService} applies
 * the active ones and resolves those that last until their check passes.
 *
 * <p>Check runs use the bounded store operations. Management calls inspect and update the store
 * directly.
 */
@Service
public class CheckSuppressionService implements AutoCloseable {

    private static final Logger logger = LoggerFactory.getLogger(CheckSuppressionService.class);

    private final CheckSuppressionStore store;
    // Provider, as checks may depend on this service themselves
    private final ObjectProvider<StatusCheck> checks;
    private final long storeTimeoutMillis;
    private final ThreadPoolExecutor storeExecutor =
            new ThreadPoolExecutor(
                    2,
                    2,
                    30,
                    TimeUnit.SECONDS,
                    new ArrayBlockingQueue<>(16),
                    Thread.ofPlatform().daemon().name("check-suppression-", 0).factory());

    public CheckSuppressionService(
            final ObjectProvider<CheckSuppressionStore> store,
            final ObjectProvider<StatusCheck> checks) {
        this(store, checks, 500);
    }

    @Autowired
    public CheckSuppressionService(
            final ObjectProvider<CheckSuppressionStore> store,
            final ObjectProvider<StatusCheck> checks,
            @Value("${ch.uetlib.monitoring.check-suppression.store-timeout-ms:500}")
                    final long storeTimeoutMillis) {
        if (storeTimeoutMillis <= 0) {
            throw new IllegalArgumentException(
                    "The check suppression store timeout must be positive.");
        }
        this.store = store.getIfAvailable(InMemoryCheckSuppressionStore::new);
        this.checks = checks;
        this.storeTimeoutMillis = storeTimeoutMillis;
        storeExecutor.allowCoreThreadTimeOut(true);
    }

    /**
     * Creates a suppression with a future {@code expiresAt}. Use {@link
     * CheckSuppression.Until#MANUAL} when targeting an item across checks.
     *
     * @throws IllegalArgumentException if the target is invalid or a future expiration is missing
     */
    public CheckSuppression create(
            final @Nullable String checkName,
            final @Nullable String itemKey,
            final CheckSuppression.Until until,
            final @Nullable Instant expiresAt,
            final @Nullable String comment) {
        final var now = Instant.now();
        if (expiresAt == null || !expiresAt.isAfter(now)) {
            throw new IllegalArgumentException("expiresAt must be in the future.");
        }
        if (checkName != null) {
            validateTarget(checkName, itemKey);
        } else if (until == CheckSuppression.Until.PASSED) {
            throw new IllegalArgumentException("PASSED suppressions require a checkName.");
        }
        final var suppression =
                new CheckSuppression(
                        UUID.randomUUID(), checkName, itemKey, until, expiresAt, comment, now);
        store.save(suppression);
        logger.info("Created {}.", suppression);
        withinStoreDeadline(
                "delete expired suppressions",
                () -> {
                    deleteExpired();
                    return true;
                },
                false);
        return suppression;
    }

    /** Lists unexpired entries, including legacy entries without an expiry for revocation. */
    public List<CheckSuppression> active() {
        return store.findActive(Instant.now());
    }

    /**
     * Loads expiring suppressions for check runs. Set {@code
     * ch.uetlib.monitoring.check-suppression.store-timeout-ms} to configure the wait for each
     * check-run store operation. The default is 500 milliseconds. A failed or timed-out read
     * returns an empty list, so the runner reports failures without applying suppressions.
     */
    public List<CheckSuppression> activeForChecks() {
        return withinStoreDeadline(
                "load suppressions",
                () ->
                        active().stream()
                                .filter(suppression -> suppression.expiresAt() != null)
                                .toList(),
                List.of());
    }

    private void deleteExpired() {
        final var now = Instant.now();
        final var expiredIds =
                store.findAll().stream()
                        .filter(suppression -> suppression.isExpired(now))
                        .map(CheckSuppression::id)
                        .collect(toSet());
        if (!expiredIds.isEmpty()) {
            store.delete(expiredIds);
            logger.info("Deleted expired check suppressions {}.", expiredIds);
        }
    }

    /** Returns the active suppressions that can match failures of the given check. */
    public List<CheckSuppression> active(final String checkName) {
        return activeForChecks().stream()
                .filter(suppression -> suppression.appliesTo(checkName))
                .toList();
    }

    /** Ends a suppression. Returns {@code false} if there is no such (active) suppression. */
    public boolean revoke(final UUID id) {
        final var exists = active().stream().anyMatch(suppression -> suppression.id().equals(id));
        if (exists) {
            store.delete(Set.of(id));
            logger.info("Revoked check suppression {}.", id);
        }
        return exists;
    }

    /** Ends suppressions whose end condition has been met. */
    public void resolve(final Collection<UUID> ids) {
        if (ids.isEmpty()) {
            return;
        }
        store.delete(ids);
        logger.info("Resolved check suppressions {}.", ids);
    }

    /**
     * Persists resolutions from the owner without delaying check results beyond the store timeout.
     */
    public void resolveForChecks(final Set<UUID> ids) {
        if (!ids.isEmpty()) {
            withinStoreDeadline(
                    "resolve suppressions",
                    () -> {
                        resolve(ids);
                        return true;
                    },
                    false);
        }
    }

    private <T> T withinStoreDeadline(
            final String operation, final Callable<T> action, final T fallback) {
        final var task = new FutureTask<>(action);
        try {
            storeExecutor.execute(task);
            return task.get(storeTimeoutMillis, TimeUnit.MILLISECONDS);
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
            logger.warn("Interrupted while attempting to {}.", operation);
        } catch (final RejectedExecutionException | TimeoutException e) {
            logger.warn("Check suppression store did not respond in time to {}.", operation);
        } catch (final ExecutionException e) {
            logger.warn("Could not {}.", operation, e.getCause());
        } finally {
            if (!task.isDone()) {
                task.cancel(true);
                storeExecutor.remove(task);
            }
        }
        return fallback;
    }

    @PreDestroy
    @Override
    public void close() {
        storeExecutor.shutdownNow();
    }

    private void validateTarget(final String checkName, final @Nullable String itemKey) {
        final var matches =
                checks.stream()
                        .filter(check -> checkName.equals(check.checkName()))
                        .limit(2)
                        .toList();
        if (matches.isEmpty()) {
            throw new IllegalArgumentException("Unknown check " + checkName + ".");
        }
        if (matches.size() > 1) {
            throw new IllegalArgumentException("Multiple checks are named " + checkName + ".");
        }
        if (itemKey != null && !(matches.getFirst() instanceof ItemizedStatusCheck<?>)) {
            throw new IllegalArgumentException("Check " + checkName + " does not report items.");
        }
    }
}
