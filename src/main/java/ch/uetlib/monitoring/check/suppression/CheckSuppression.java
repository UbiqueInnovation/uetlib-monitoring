package ch.uetlib.monitoring.check.suppression;

import org.jspecify.annotations.Nullable;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Suppresses failures of a check, of an item of a check, or of an item in every check. A {@code
 * null} {@link #checkName()} or {@link #itemKey()} matches any check or item; at least one of them
 * must be set:
 *
 * <ul>
 *   <li>{@code checkName} only: the whole check
 *   <li>{@code checkName} and {@code itemKey}: one item of one check
 *   <li>{@code itemKey} only: that item in every {@link
 *       ch.uetlib.monitoring.check.ItemizedStatusCheck}
 * </ul>
 *
 * @param checkName a {@link ch.uetlib.monitoring.check.StatusCheck#checkName()}, or {@code null}
 *     for every check
 * @param itemKey a {@link ch.uetlib.monitoring.check.models.CheckItem#key()} (build it with {@link
 *     ch.uetlib.monitoring.check.models.CheckItem#key(String, String)}), or {@code null} for every
 *     item (and for failures of checks that report no items)
 * @param until when the suppression ends, besides being revoked or expiring
 * @param expiresAt the latest time the suppression applies. A legacy entry may have {@code null}
 *     here and is retained for administration only.
 */
public record CheckSuppression(
        UUID id,
        @Nullable String checkName,
        @Nullable String itemKey,
        Until until,
        @Nullable Instant expiresAt,
        @Nullable String comment,
        Instant createdAt) {

    /** When a suppression ends, besides being revoked or expiring. */
    public enum Until {
        /**
         * A check-specific suppression ends when it matches no failures by default. An itemized
         * check can customize that rule through {@link
         * ch.uetlib.monitoring.check.ItemizedStatusCheck#isResolved}. A designated check runner
         * evaluates recovery. The expiry still applies if no runner resolves it.
         */
        PASSED,
        /** Only when revoked or expired. */
        MANUAL
    }

    public CheckSuppression {
        if (checkName == null && itemKey == null) {
            throw new IllegalArgumentException("Either checkName or itemKey must be set.");
        }
        if (checkName != null && checkName.isBlank()) {
            throw new IllegalArgumentException("checkName must not be blank.");
        }
        if (itemKey != null && itemKey.isBlank()) {
            throw new IllegalArgumentException("itemKey must not be blank.");
        }
    }

    /** Whether this suppression can match failures of the given check. */
    public boolean appliesTo(final String checkName) {
        return this.checkName == null || this.checkName.equals(checkName);
    }

    /**
     * Whether this suppression matches a failure of the given check. Pass a {@code null} item key
     * for a check that reports no items; only suppressions of the whole check match those.
     */
    public boolean matches(final String checkName, final @Nullable String itemKey) {
        return appliesTo(checkName) && (this.itemKey == null || this.itemKey.equals(itemKey));
    }

    /** Whether this suppression lasts until the given check passes (not across all checks). */
    public boolean isUntilPassedOf(final String checkName) {
        return until == Until.PASSED && Objects.equals(this.checkName, checkName);
    }

    public boolean isExpired(final Instant now) {
        return expiresAt != null && !expiresAt.isAfter(now);
    }
}
