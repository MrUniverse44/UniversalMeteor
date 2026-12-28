package me.blueslime.meteor.configuration.api;

import java.util.*;

/** APPLIED/UNCHANGED are successful. REJECTED retains the last good revision, if any. */
public record ReloadResult<T>(
    Status status,
    Optional<ConfigurationSnapshot<T>> active,
    List<ConfigurationIssue> issues
) {
    public enum Status {
        APPLIED,
        UNCHANGED,
        REJECTED
    }

    public ReloadResult {
        Objects.requireNonNull(status);
        Objects.requireNonNull(active);
        issues = List.copyOf(issues);
        if (status != Status.REJECTED && active.isEmpty()) {
            throw new IllegalArgumentException("No active revision");
        }
        if (status == Status.REJECTED && issues.isEmpty()) {
            throw new IllegalArgumentException("Rejection needs diagnostics");
        }
    }

    public boolean successful() {
        return status != Status.REJECTED;
    }
}
