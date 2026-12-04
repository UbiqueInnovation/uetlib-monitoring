package ch.uetlib.monitoring.check.suppression;

import static java.util.stream.Collectors.toSet;

import ch.uetlib.monitoring.check.StatusCheck;

import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Manages {@link CheckSuppression}s. {@link ch.uetlib.monitoring.check.StatusCheckService} applies
 * the active ones and resolves those that last until their check passes.
 *
 * <p>Checks may inject this service to take the current suppressions into account.
 */
@Service
public class CheckSuppressionService {

    private static final Logger logger = LoggerFactory.getLogger(CheckSuppressionService.class);

    private final CheckSuppressionStore store;
    // Provider, as checks may depend on this service themselves
    private final ObjectProvider<StatusCheck> checks;

    public CheckSuppressionService(
            final ObjectProvider<CheckSuppressionStore> store,
            final ObjectProvider<StatusCheck> checks) {
        this.store = store.getIfAvailable(InMemoryCheckSuppressionStore::new);
        this.checks = checks;
    }

    /**
     * Creates a suppression.
     *
     * @throws IllegalArgumentException if neither {@code checkName} nor {@code itemKey} is set, the
     *     check is unknown, or {@code expiresAt} is not in the future
     */
    public CheckSuppression create(
            final @Nullable String checkName,
            final @Nullable String itemKey,
            final CheckSuppression.Until until,
            final @Nullable Instant expiresAt,
            final @Nullable String comment) {
        final var now = Instant.now();
        if (checkName != null && !checkNames().contains(checkName)) {
            throw new IllegalArgumentException("Unknown check " + checkName + ".");
        }
        if (expiresAt != null && !expiresAt.isAfter(now)) {
            throw new IllegalArgumentException("expiresAt must be in the future.");
        }
        final var suppression =
                new CheckSuppression(
                        UUID.randomUUID(), checkName, itemKey, until, expiresAt, comment, now);
        store.save(suppression);
        logger.info("Created {}.", suppression);
        return suppression;
    }

    /** Returns all suppressions that have not expired, deleting the expired ones. */
    public List<CheckSuppression> active() {
        final var now = Instant.now();
        final var suppressions = store.findAll();
        final var expiredIds =
                suppressions.stream()
                        .filter(suppression -> suppression.isExpired(now))
                        .map(CheckSuppression::id)
                        .collect(toSet());
        if (!expiredIds.isEmpty()) {
            store.delete(expiredIds);
            logger.info("Deleted expired check suppressions {}.", expiredIds);
        }
        return suppressions.stream()
                .filter(suppression -> !expiredIds.contains(suppression.id()))
                .toList();
    }

    /** Returns the active suppressions that can match failures of the given check. */
    public List<CheckSuppression> active(final String checkName) {
        return active().stream().filter(suppression -> suppression.appliesTo(checkName)).toList();
    }

    /** Ends a suppression. Returns {@code false} if there is no such (active) suppression. */
    public boolean revoke(final UUID id) {
        final var exists = store.findAll().stream().anyMatch(s -> s.id().equals(id));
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

    private Set<String> checkNames() {
        return checks.stream().map(StatusCheck::checkName).collect(toSet());
    }
}
