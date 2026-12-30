package ch.uetlib.monitoring.check;

import static ch.uetlib.core.utils.StringUtils.requireNonBlankElse;

import static java.util.stream.Collectors.toSet;

import ch.uetlib.core.executor.VirtualThreadUtils;
import ch.uetlib.monitoring.check.models.CheckFailed;
import ch.uetlib.monitoring.check.models.CheckItem;
import ch.uetlib.monitoring.check.models.CheckItemResult;
import ch.uetlib.monitoring.check.models.CheckLevel;
import ch.uetlib.monitoring.check.models.CheckResult;
import ch.uetlib.monitoring.check.models.CheckResults;
import ch.uetlib.monitoring.check.models.CheckStatus;
import ch.uetlib.monitoring.check.suppression.CheckSuppression;
import ch.uetlib.monitoring.check.suppression.CheckSuppressionService;

import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Runs checks and reports observed failures alongside their active suppressions.
 *
 * <p>In Spring, set {@code ch.uetlib.monitoring.check-suppression.enabled=true} to apply
 * suppressions without HTTP management routes. Enabling the {@link
 * ch.uetlib.monitoring.controller.CheckSuppressionController} also enables suppression for check
 * runs.
 */
@Service
public final class StatusCheckService {

    private static final Logger logger = LoggerFactory.getLogger(StatusCheckService.class);

    private final Collection<StatusCheck> checks;
    private final @Nullable CheckSuppressionService suppressionService;

    /** Creates a standalone check runner with suppression disabled. */
    public StatusCheckService(final Collection<StatusCheck> checks) {
        this(checks, null);
    }

    public StatusCheckService(
            final Collection<StatusCheck> checks,
            final @Nullable CheckSuppressionService suppressionService) {
        this.checks = checks;
        this.suppressionService = suppressionService;
    }

    @Autowired
    public StatusCheckService(
            final Collection<StatusCheck> checks,
            final @Nullable CheckSuppressionService suppressionService,
            @Value("${ch.uetlib.monitoring.check-suppression.enabled:false}") final boolean enabled,
            @Value("${ch.uetlib.monitoring.check-suppression.endpoints.enabled:false}")
                    final boolean endpointsEnabled) {
        this(checks, enabled || endpointsEnabled ? suppressionService : null);
    }

    public CheckResults runChecks(final CheckLevel checkLevel) {
        return runChecks(checkLevel, null);
    }

    /** Runs the selected checks and reads suppressions for the results. */
    public CheckResults runChecks(
            final CheckLevel checkLevel, final @Nullable List<String> checkNames) {
        return runChecks(checkLevel, checkNames, false);
    }

    /**
     * Runs checks and resolves check-specific {@link CheckSuppression.Until#PASSED} suppressions
     * whose recovery condition is met. {@link
     * ch.uetlib.monitoring.service.MonitoringService#heartbeat()} calls this; without a heartbeat,
     * call it regularly yourself, or these suppressions only end when revoked or expired.
     */
    public CheckResults runChecksAndResolveSuppressions(final CheckLevel checkLevel) {
        return runChecks(checkLevel, null, true);
    }

    private CheckResults runChecks(
            final CheckLevel checkLevel,
            final @Nullable List<String> checkNames,
            final boolean resolve) {
        final var suppressions =
                suppressionService == null
                        ? List.<CheckSuppression>of()
                        : suppressionService.activeForChecks();
        final var filteredChecks =
                checkNames == null
                        ? checks.stream()
                        : checks.stream().filter(check -> checkNames.contains(check.checkName()));

        final var evaluations =
                VirtualThreadUtils.mapAll(
                                (StatusCheck check) -> evaluate(check, suppressions, resolve),
                                filteredChecks)
                        .toList();
        if (resolve && suppressionService != null) {
            final var resolvedIds =
                    evaluations.stream()
                            .flatMap(evaluation -> evaluation.resolvedIds().stream())
                            .collect(toSet());
            suppressionService.resolveForChecks(resolvedIds);
        }

        return new CheckResults(
                evaluations.stream()
                        .map(Evaluation::result)
                        .filter(result -> result.level().isSameOrMoreSevereThan(checkLevel))
                        .sorted(Comparator.comparing(result -> result.check().getName()))
                        .toList());
    }

    private static Evaluation evaluate(
            final StatusCheck check,
            final List<CheckSuppression> suppressions,
            final boolean resolve) {
        final var checkClass = check.getClass();
        var checkName = checkClass.getSimpleName();
        try {
            checkName = check.checkName();
            if (check instanceof final ItemizedStatusCheck<?> itemizedCheck) {
                return evaluateItemized(itemizedCheck, checkName, suppressions, resolve);
            }
            return evaluatePlain(check, checkName, suppressions, resolve);
        } catch (final Exception e) {
            logger.warn("{} threw an uncaught exception.", checkClass.getName(), e);
            final var reason = requireNonBlankElse(e.getMessage(), e.getClass().getSimpleName());
            final var context = Map.of("check", checkClass, "exception", e.getClass());
            return new Evaluation(
                    new CheckResult(
                            StatusCheckService.class,
                            CheckLevel.ERROR,
                            new CheckFailed(reason, context),
                            checkName,
                            List.of(),
                            List.of()),
                    Set.of());
        }
    }

    private static <I extends CheckItem> Evaluation evaluateItemized(
            final ItemizedStatusCheck<I> check,
            final String checkName,
            final List<CheckSuppression> suppressions,
            final boolean resolve) {
        final var items = check.failingItems();
        final var active = new ArrayList<CheckSuppression>();
        final var resolvedIds = new HashSet<UUID>();
        for (final var suppression : applicableSuppressions(checkName, suppressions)) {
            if (resolve
                    && suppression.isUntilPassedOf(checkName)
                    && isResolved(check, checkName, suppression, items)) {
                resolvedIds.add(suppression.id());
            } else {
                active.add(suppression);
            }
        }

        final var status =
                items.isEmpty()
                        ? CheckStatus.CHECK_PASSED
                        : new CheckFailed(check.failureReason(items), check.context(items));
        final var wholeCheckIds =
                items.isEmpty() ? List.<UUID>of() : matchingIds(checkName, null, active);
        final var itemResults =
                items.stream()
                        .map(CheckItem::key)
                        .map(key -> new CheckItemResult(key, matchingIds(checkName, key, active)))
                        .toList();
        return new Evaluation(
                new CheckResult(
                        check.getClass(),
                        check.level(),
                        status,
                        checkName,
                        wholeCheckIds,
                        itemResults),
                resolvedIds);
    }

    private static <I extends CheckItem> boolean isResolved(
            final ItemizedStatusCheck<I> check,
            final String checkName,
            final CheckSuppression suppression,
            final List<I> items) {
        final var matching =
                items.stream().filter(item -> suppression.matches(checkName, item.key())).toList();
        try {
            return check.isResolved(suppression, matching);
        } catch (final RuntimeException e) {
            logger.warn(
                    "Could not evaluate recovery for check suppression {}.", suppression.id(), e);
            return false;
        }
    }

    private static Evaluation evaluatePlain(
            final StatusCheck check,
            final String checkName,
            final List<CheckSuppression> suppressions,
            final boolean resolve) {
        final var observed = check.result();
        final var wholeCheck =
                applicableSuppressions(checkName, suppressions).stream()
                        .filter(suppression -> suppression.itemKey() == null)
                        .toList();
        final var resolvedIds =
                resolve && observed.result().passed()
                        ? wholeCheck.stream()
                                .filter(suppression -> suppression.isUntilPassedOf(checkName))
                                .map(CheckSuppression::id)
                                .collect(toSet())
                        : Set.<UUID>of();
        final var suppressionIds =
                observed.result().passed()
                        ? List.<UUID>of()
                        : wholeCheck.stream().map(CheckSuppression::id).toList();
        return new Evaluation(
                new CheckResult(
                        observed.check(),
                        observed.level(),
                        observed.result(),
                        checkName,
                        suppressionIds,
                        List.of()),
                resolvedIds);
    }

    private static List<CheckSuppression> applicableSuppressions(
            final String checkName, final List<CheckSuppression> suppressions) {
        final var now = Instant.now();
        return suppressions.stream()
                .filter(suppression ->
                        suppression.appliesTo(checkName) && !suppression.isExpired(now))
                .toList();
    }

    private static List<UUID> matchingIds(
            final String checkName,
            final @Nullable String itemKey,
            final List<CheckSuppression> suppressions) {
        return suppressions.stream()
                .filter(suppression -> suppression.matches(checkName, itemKey))
                .map(CheckSuppression::id)
                .toList();
    }

    private record Evaluation(CheckResult result, Set<UUID> resolvedIds) {}
}
