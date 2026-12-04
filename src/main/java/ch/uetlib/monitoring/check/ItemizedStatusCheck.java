package ch.uetlib.monitoring.check;

import ch.uetlib.monitoring.check.models.CheckFailed;
import ch.uetlib.monitoring.check.models.CheckItem;
import ch.uetlib.monitoring.check.models.CheckStatus;
import ch.uetlib.monitoring.check.suppression.CheckSuppression;

import org.jspecify.annotations.Nullable;

import java.util.List;

/**
 * A {@link StatusCheck} that reports its failures as individual {@link CheckItem}s, so that each of
 * them can be suppressed on its own (see {@link
 * ch.uetlib.monitoring.check.suppression.CheckSuppressionService}).
 *
 * <p>{@link StatusCheckService} evaluates {@link #failingItems()}, leaves out suppressed items and
 * builds the result from {@link #failureReason(List)} and {@link #context(List)}. Report
 * <em>all</em> failing items, including suppressed ones: suppressions that last until the check
 * passes are resolved from what this check reports (see {@link #isResolved(CheckSuppression,
 * List)}).
 *
 * @param <I> the type of the items this check reports
 */
public interface ItemizedStatusCheck<I extends CheckItem> extends StatusCheck {

    /** Returns all currently failing items. The check passes if the list is empty. */
    List<I> failingItems();

    /** Returns the reason reported for the given, non-empty list of failing items. */
    String failureReason(List<I> items);

    /**
     * Returns the context reported for the given, non-empty list of failing items. Defaults to the
     * items themselves; override to keep a check's existing context shape.
     */
    default @Nullable Object context(final List<I> items) {
        return items;
    }

    /**
     * Decides whether a suppression of this check that lasts {@link CheckSuppression.Until#PASSED
     * until the check passes} has been resolved and is removed. Called on every evaluation with the
     * failing items the suppression matches.
     *
     * <p>By default, a suppression is resolved once it matches no failing item anymore. Override
     * for custom logic, e.g. resolve once a dataset has a newer run than {@link
     * CheckSuppression#createdAt()}, even if it is still failing.
     */
    default boolean isResolved(
            final CheckSuppression suppression, final List<I> matchingFailingItems) {
        return matchingFailingItems.isEmpty();
    }

    /**
     * Returns the unsuppressed result: {@link StatusCheckService} applies suppressions without
     * calling this method.
     */
    @Override
    default CheckStatus check() {
        final var items = failingItems();
        if (items.isEmpty()) {
            return CheckStatus.CHECK_PASSED;
        }
        return new CheckFailed(failureReason(items), context(items));
    }
}
