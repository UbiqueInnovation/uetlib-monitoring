package ch.uetlib.monitoring.check.models;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;
import java.util.UUID;

/** The key of an observed failure and the whole-check or item suppressions that match it. */
public record CheckItemResult(String key, List<UUID> suppressionIds) {

    public CheckItemResult {
        suppressionIds = List.copyOf(suppressionIds);
    }

    @JsonProperty
    public boolean suppressed() {
        return !suppressionIds.isEmpty();
    }
}
