package me.blueslime.meteor.core.events;

import java.util.List;
import java.util.Objects;

/** Immutable outcome of one publication. Listener exceptions are never lost. */
public record DispatchReport(
    int matched,
    int invoked,
    int skippedCancelled,
    int skippedInactive,
    List<EventFailure> failures,
    StopReason stopReason
) {
    public enum StopReason {
        COMPLETED,
        FAIL_FAST,
        INTERRUPTED
    }

    public DispatchReport {
        failures = List.copyOf(failures);
        Objects.requireNonNull(stopReason, "stopReason");
        if (matched < 0
            || invoked < 0
            || skippedCancelled < 0
            || skippedInactive < 0
            || failures.size() > invoked
            || (long) invoked + skippedCancelled + skippedInactive > matched) {
            throw new IllegalArgumentException("Inconsistent event dispatch counts");
        }
        if (stopReason == StopReason.COMPLETED
            && invoked + skippedCancelled + skippedInactive != matched) {
            throw new IllegalArgumentException(
                "Completed dispatch must account for every candidate"
            );
        }
    }

    public int succeeded() {
        return invoked - failures.size();
    }

    public int notVisited() {
        return matched - invoked - skippedCancelled - skippedInactive;
    }

    public boolean successful() {
        return failures.isEmpty() && stopReason == StopReason.COMPLETED;
    }

    public DispatchReport orThrow() {
        if (!successful()) {
            throw new EventDispatchException(this);
        }
        return this;
    }
}
