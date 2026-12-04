package ch.uetlib.monitoring.check;

import static ch.uetlib.core.utils.StringUtils.requireNonBlankElse;

import static java.util.stream.Collectors.toCollection;
import static java.util.stream.Collectors.toSet;

import ch.uetlib.core.executor.VirtualThreadUtils;
import ch.uetlib.monitoring.check.models.CheckFailed;
import ch.uetlib.monitoring.check.models.CheckItem;
import ch.uetlib.monitoring.check.models.CheckLevel;
import ch.uetlib.monitoring.check.models.CheckResult;
import ch.uetlib.monitoring.check.models.CheckResults;
import ch.uetlib.monitoring.check.models.CheckStatus;
import ch.uetlib.monitoring.check.models.SuppressedCheckItem;
import ch.uetlib.monitoring.check.suppression.CheckSuppression;
import ch.uetlib.monitoring.check.suppression.CheckSuppressionService;

import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Runs the {@link StatusCheck}s and applies the active {@link CheckSuppression}s:
 *
 * <ul>
 *   <li>Suppressed items of an {@link ItemizedStatusCheck} are listed under {@code suppressed} in
 *       the context instead of being reported as failures.
 *   <li>A check whose failures are all suppressed still fails, but at level {@link
 *       CheckLevel#INFO}, so it only shows up when asking for that level.
 *   <li>Suppressions that last {@link CheckSuppression.Until#PASSED until the check passes} are
 *       resolved once it does.
 * </ul>
 */
@Service
public final class StatusCheckService {

    private static final String SUPPRESSED_REASON_SUFFIX = " (suppressed)";

    private final Logger logger = LoggerFactory.getLogger(StatusCheckService.class);

    private final Collection<StatusCheck> checks;
    private final CheckSuppressionService suppressionService;

    public StatusCheckService(
            final Collection<StatusCheck> checks,
            final CheckSuppressionService suppressionService) {
        this.checks = checks;
        this.suppressionService = suppressionService;
    }

    public CheckResults runChecks(final CheckLevel checkLevel) {
        return runChecks(checkLevel, null);
    }

    public CheckResults runChecks(
            final CheckLevel checkLevel, final @Nullable List<String> checkClassNames) {
        final var suppressions = activeSuppressions();
        final var filteredChecks =
                checkClassNames == null
                        ? checks.stream()
                        : checks.stream()
                                .filter(check -> checkClassNames.contains(check.checkName()));

        final var evaluations =
                VirtualThreadUtils.mapAll(
                                (StatusCheck check) -> evaluate(check, suppressions),
                                filteredChecks)
                        .toList();
        resolveSuppressions(suppressions, evaluations, checkClassNames == null);

        final var results =
                evaluations.stream()
                        .map(Evaluation::result)
                        .filter(result -> result.level().isSameOrMoreSevereThan(checkLevel))
                        .sorted(Comparator.comparing(result -> result.check().getCanonicalName()))
                        .toList();
        return new CheckResults(results);
    }

    private List<CheckSuppression> activeSuppressions() {
        try {
            return suppressionService.active();
        } catch (final RuntimeException e) {
            // Rather report suppressed failures than no results at all
            logger.warn("Could not load check suppressions, applying none.", e);
            return List.of();
        }
    }

    private Evaluation evaluate(
            final StatusCheck check, final List<CheckSuppression> suppressions) {
        final var checkClass = check.getClass();
        try {
            if (check instanceof final ItemizedStatusCheck<?> itemizedCheck) {
                return evaluateItemized(itemizedCheck, suppressions);
            }
            return evaluatePlain(check, suppressions);
        } catch (final Exception e) {
            logger.warn("{} threw an uncaught exception.", checkClass.getCanonicalName(), e);
            final var reason = requireNonBlankElse(e.getMessage(), e.getClass().getSimpleName());
            final var context = Map.of("check", checkClass, "exception", e.getClass());
            final var result =
                    new CheckResult(
                            StatusCheckService.class,
                            CheckLevel.ERROR,
                            new CheckFailed(reason, context));
            return new Evaluation(result, true, Set.of(), Set.of());
        }
    }

    private <I extends CheckItem> Evaluation evaluateItemized(
            final ItemizedStatusCheck<I> check, final List<CheckSuppression> suppressions) {
        final var checkName = check.checkName();
        final var applicableSuppressions =
                suppressions.stream()
                        .filter(suppression -> suppression.appliesTo(checkName))
                        .toList();
        final var items = check.failingItems();

        final var unsuppressedItems = new ArrayList<I>();
        final var suppressedItems = new ArrayList<SuppressedCheckItem>();
        for (final var item : items) {
            final var suppressionIds =
                    applicableSuppressions.stream()
                            .filter(suppression -> suppression.matches(checkName, item.key()))
                            .map(CheckSuppression::id)
                            .toList();
            if (suppressionIds.isEmpty()) {
                unsuppressedItems.add(item);
            } else {
                suppressedItems.add(new SuppressedCheckItem(item, suppressionIds));
            }
        }

        final var resolvedSuppressionIds =
                applicableSuppressions.stream()
                        .filter(suppression -> suppression.isUntilPassedOf(checkName))
                        .filter(suppression ->
                                check.isResolved(
                                        suppression, matchingItems(checkName, suppression, items)))
                        .map(CheckSuppression::id)
                        .collect(toSet());

        final var result = itemizedResult(check, items, unsuppressedItems, suppressedItems);
        final var failingItemKeys = items.stream().map(CheckItem::key).collect(toSet());
        return new Evaluation(result, false, failingItemKeys, resolvedSuppressionIds);
    }

    private static <I extends CheckItem> List<I> matchingItems(
            final String checkName, final CheckSuppression suppression, final List<I> items) {
        return items.stream().filter(item -> suppression.matches(checkName, item.key())).toList();
    }

    private static <I extends CheckItem> CheckResult itemizedResult(
            final ItemizedStatusCheck<I> check,
            final List<I> items,
            final List<I> unsuppressedItems,
            final List<SuppressedCheckItem> suppressedItems) {
        final var checkClass = check.getClass();
        if (items.isEmpty()) {
            return new CheckResult(checkClass, check.level(), CheckStatus.CHECK_PASSED);
        }
        if (suppressedItems.isEmpty()) {
            return new CheckResult(
                    checkClass,
                    check.level(),
                    new CheckFailed(check.failureReason(items), check.context(items)));
        }
        if (unsuppressedItems.isEmpty()) {
            return new CheckResult(
                    checkClass,
                    CheckLevel.INFO,
                    new CheckFailed(
                            check.failureReason(items) + SUPPRESSED_REASON_SUFFIX,
                            Map.of("suppressed", List.copyOf(suppressedItems))));
        }
        final var context = new LinkedHashMap<String, @Nullable Object>();
        context.put("failures", check.context(unsuppressedItems));
        context.put("suppressed", List.copyOf(suppressedItems));
        return new CheckResult(
                checkClass,
                check.level(),
                new CheckFailed(check.failureReason(unsuppressedItems), context));
    }

    /** Checks reporting no items can only be suppressed as a whole. */
    private static Evaluation evaluatePlain(
            final StatusCheck check, final List<CheckSuppression> suppressions) {
        final var checkName = check.checkName();
        final var result = check.result();
        final var wholeCheckSuppressions =
                suppressions.stream()
                        .filter(suppression -> suppression.matches(checkName, null))
                        .toList();

        if (!(result.result() instanceof final CheckFailed failed)) {
            final var resolvedSuppressionIds =
                    wholeCheckSuppressions.stream()
                            .filter(suppression -> suppression.isUntilPassedOf(checkName))
                            .map(CheckSuppression::id)
                            .collect(toSet());
            return new Evaluation(result, false, Set.of(), resolvedSuppressionIds);
        }
        if (wholeCheckSuppressions.isEmpty()) {
            return new Evaluation(result, false, Set.of(), Set.of());
        }

        final var context = new LinkedHashMap<String, @Nullable Object>();
        context.put(
                "suppressionIds",
                wholeCheckSuppressions.stream().map(CheckSuppression::id).toList());
        context.put("context", failed.context());
        final var suppressedResult =
                new CheckResult(
                        result.check(),
                        CheckLevel.INFO,
                        new CheckFailed(failed.reason() + SUPPRESSED_REASON_SUFFIX, context));
        return new Evaluation(suppressedResult, false, Set.of(), Set.of());
    }

    private void resolveSuppressions(
            final List<CheckSuppression> suppressions,
            final List<Evaluation> evaluations,
            final boolean allChecksEvaluated) {
        final var resolvedSuppressionIds =
                evaluations.stream()
                        .flatMap(evaluation -> evaluation.resolvedSuppressionIds().stream())
                        .collect(toCollection(HashSet::new));

        // A suppression of an item in every check has passed once no check reports that item.
        // Only decidable when all checks ran without throwing.
        if (allChecksEvaluated && evaluations.stream().noneMatch(Evaluation::threw)) {
            final var failingItemKeys =
                    evaluations.stream()
                            .flatMap(evaluation -> evaluation.failingItemKeys().stream())
                            .collect(toSet());
            suppressions.stream()
                    .filter(suppression -> suppression.checkName() == null)
                    .filter(suppression -> suppression.until() == CheckSuppression.Until.PASSED)
                    .filter(suppression -> !failingItemKeys.contains(suppression.itemKey()))
                    .map(CheckSuppression::id)
                    .forEach(resolvedSuppressionIds::add);
        }

        try {
            suppressionService.resolve(resolvedSuppressionIds);
        } catch (final RuntimeException e) {
            logger.warn("Could not resolve check suppressions {}.", resolvedSuppressionIds, e);
        }
    }

    private record Evaluation(
            CheckResult result,
            boolean threw,
            Set<String> failingItemKeys,
            Set<UUID> resolvedSuppressionIds) {}
}
