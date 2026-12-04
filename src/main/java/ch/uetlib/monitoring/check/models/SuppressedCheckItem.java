package ch.uetlib.monitoring.check.models;

import java.util.List;
import java.util.UUID;

/**
 * A failing {@link CheckItem} that is not reported as a failure because of the listed check
 * suppressions. Part of the context of a check result.
 */
public record SuppressedCheckItem(CheckItem item, List<UUID> suppressionIds) {

    public SuppressedCheckItem {
        suppressionIds = List.copyOf(suppressionIds);
    }
}
