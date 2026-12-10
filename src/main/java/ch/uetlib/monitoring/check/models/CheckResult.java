package ch.uetlib.monitoring.check.models;

import com.fasterxml.jackson.annotation.JsonProperty;

import jakarta.validation.constraints.NotNull;

import java.util.List;
import java.util.UUID;

/**
 * An observed check result. Use {@link #checkName()} and {@link CheckItemResult#key()} as
 * suppression targets. The check-level {@code suppressionIds} identify whole-check suppressions,
 * and each item lists all suppressions that match its key. The reported level and failure context
 * reflect the observed check.
 */
public record CheckResult(
        @NotNull Class<?> check,
        @NotNull CheckLevel level,
        @NotNull CheckStatus result,
        String checkName,
        List<UUID> suppressionIds,
        List<CheckItemResult> items) {

    public CheckResult {
        suppressionIds = List.copyOf(suppressionIds);
        items = List.copyOf(items);
    }

    public CheckResult(final Class<?> check, final CheckLevel level, final CheckStatus result) {
        this(check, level, result, check.getSimpleName(), List.of(), List.of());
    }

    /** Returns whether the check has a failure eligible to alert. */
    @JsonProperty
    public boolean alertable() {
        return !result.passed()
                && suppressionIds.isEmpty()
                && (items.isEmpty() || items.stream().anyMatch(item -> !item.suppressed()));
    }
}
