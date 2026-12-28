package me.blueslime.meteor.extensions.runtime;

import me.blueslime.meteor.core.lifecycle.LifecycleTimeouts;
import java.time.Duration;
import java.util.Objects;

/**
 * Drain budget covers managed callbacks/tasks/timers per stop operation, not arbitrary hook
 * execution.
 */
public record RuntimeOptions(
    Duration drainTimeout,
    LifecycleTimeouts hooks,
    int stagingParallelism
) {
    /**
     * Existing construction uses conservative I/O parallelism. Set 1 for strictly serial staging.
     */
    public RuntimeOptions(Duration drainTimeout, LifecycleTimeouts hooks) {
        this(
            drainTimeout,
            hooks,
            Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors()))
        );
    }

    public RuntimeOptions {
        Objects.requireNonNull(drainTimeout);
        Objects.requireNonNull(hooks);
        if (drainTimeout.isNegative() || drainTimeout.isZero()) {
            throw new IllegalArgumentException("Positive drain timeout required");
        }
        drainTimeout.toNanos();
        if (stagingParallelism < 1 || stagingParallelism > 64) {
            throw new IllegalArgumentException("Staging parallelism must be in [1, 64]");
        }
    }

    public static RuntimeOptions defaults() {
        return new RuntimeOptions(Duration.ofSeconds(10), LifecycleTimeouts.DEFAULT);
    }
}
