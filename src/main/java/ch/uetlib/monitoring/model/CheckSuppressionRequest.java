package ch.uetlib.monitoring.model;

import ch.uetlib.monitoring.check.suppression.CheckSuppression;

import jakarta.validation.constraints.NotNull;

import org.jspecify.annotations.Nullable;

import java.time.Instant;

/**
 * Creates a {@link CheckSuppression}, see {@link
 * ch.uetlib.monitoring.check.suppression.CheckSuppressionService#create}.
 */
public record CheckSuppressionRequest(
        @Nullable String checkName,
        @Nullable String itemKey,
        @NotNull CheckSuppression.Until until,
        @Nullable Instant expiresAt,
        @Nullable String comment) {}
