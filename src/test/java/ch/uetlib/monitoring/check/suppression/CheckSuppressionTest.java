package ch.uetlib.monitoring.check.suppression;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.uetlib.monitoring.check.suppression.CheckSuppression.Until;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

class CheckSuppressionTest {

    @Test
    void requiresCheckNameOrItemKey() {
        assertThatThrownBy(() -> suppression(null, null, Until.MANUAL))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> suppression(" ", null, Until.MANUAL))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> suppression(null, "", Until.MANUAL))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void wholeCheck() {
        final var suppression = suppression("JobCheck", null, Until.MANUAL);

        assertThat(suppression.appliesTo("JobCheck")).isTrue();
        assertThat(suppression.appliesTo("OtherCheck")).isFalse();
        assertThat(suppression.matches("JobCheck", "job:a")).isTrue();
        assertThat(suppression.matches("JobCheck", null)).isTrue();
        assertThat(suppression.matches("OtherCheck", "job:a")).isFalse();
    }

    @Test
    void itemOfCheck() {
        final var suppression = suppression("JobCheck", "job:a", Until.MANUAL);

        assertThat(suppression.matches("JobCheck", "job:a")).isTrue();
        assertThat(suppression.matches("JobCheck", "job:b")).isFalse();
        assertThat(suppression.matches("JobCheck", null)).isFalse();
        assertThat(suppression.matches("OtherCheck", "job:a")).isFalse();
    }

    @Test
    void itemInEveryCheck() {
        final var suppression = suppression(null, "job:a", Until.MANUAL);

        assertThat(suppression.appliesTo("JobCheck")).isTrue();
        assertThat(suppression.appliesTo("OtherCheck")).isTrue();
        assertThat(suppression.matches("JobCheck", "job:a")).isTrue();
        assertThat(suppression.matches("OtherCheck", "job:a")).isTrue();
        assertThat(suppression.matches("JobCheck", "job:b")).isFalse();
        assertThat(suppression.matches("JobCheck", null)).isFalse();
    }

    @Test
    void isUntilPassedOf() {
        assertThat(suppression("JobCheck", "job:a", Until.PASSED).isUntilPassedOf("JobCheck"))
                .isTrue();
        assertThat(suppression("JobCheck", "job:a", Until.PASSED).isUntilPassedOf("OtherCheck"))
                .isFalse();
        assertThat(suppression("JobCheck", "job:a", Until.MANUAL).isUntilPassedOf("JobCheck"))
                .isFalse();
        // Resolved across all checks, not by a single one
        assertThat(suppression(null, "job:a", Until.PASSED).isUntilPassedOf("JobCheck")).isFalse();
    }

    @Test
    void isExpired() {
        final var now = Instant.now();
        assertThat(suppressionExpiringAt(null).isExpired(now)).isFalse();
        assertThat(suppressionExpiringAt(now.plusSeconds(1)).isExpired(now)).isFalse();
        assertThat(suppressionExpiringAt(now).isExpired(now)).isTrue();
        assertThat(suppressionExpiringAt(now.minus(Duration.ofDays(1))).isExpired(now)).isTrue();
    }

    private static CheckSuppression suppression(
            final @Nullable String checkName, final @Nullable String itemKey, final Until until) {
        return new CheckSuppression(
                UUID.randomUUID(), checkName, itemKey, until, null, null, Instant.now());
    }

    private static CheckSuppression suppressionExpiringAt(final @Nullable Instant expiresAt) {
        return new CheckSuppression(
                UUID.randomUUID(), "JobCheck", null, Until.MANUAL, expiresAt, null, Instant.now());
    }
}
