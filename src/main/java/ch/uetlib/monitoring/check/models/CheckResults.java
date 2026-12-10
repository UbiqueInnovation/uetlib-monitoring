package ch.uetlib.monitoring.check.models;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.Collection;

public record CheckResults(Collection<CheckResult> checks) {

    /** Returns whether every reported check passed. */
    @JsonProperty
    public boolean allPassed() {
        return checks.stream().map(CheckResult::result).allMatch(CheckStatus::passed);
    }

    /** Use this value to decide whether the reported failures should trigger an alert. */
    @JsonProperty
    public boolean hasAlertableFailures() {
        return checks.stream().anyMatch(CheckResult::alertable);
    }
}
