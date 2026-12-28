package me.blueslime.meteor.core.lifecycle;

import java.time.Duration;
import java.util.Objects;

/**
 * Cooperative, per-hook budgets measured using monotonic time. stop also budgets each individual
 * resource close. No forced interruption or kill.
 */
public record LifecycleTimeouts(
    Duration start,
    Duration stop
) {
    public static final LifecycleTimeouts DEFAULT = new LifecycleTimeouts(
        Duration.ofSeconds(30),
        Duration.ofSeconds(30)
    );

    public LifecycleTimeouts {
        validate(start, "start");
        validate(stop, "stop");
    }

    private static void validate(Duration duration, String name) {
        Objects.requireNonNull(duration, name);
        if (duration.isNegative() || duration.isZero()) {
            throw new IllegalArgumentException(name + " timeout must be positive");
        }
        try {
            duration.toNanos();
        } catch (ArithmeticException ex) {
            throw new IllegalArgumentException(name + " timeout exceeds nanosecond range", ex);
        }
    }
}
