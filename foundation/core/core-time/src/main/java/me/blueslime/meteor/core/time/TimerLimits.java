package me.blueslime.meteor.core.time;

import java.time.Duration;

/** Bounds active registrations globally. Concurrency is separately bounded by TaskExecutor. */
public record TimerLimits(
    int maxScheduled,
    Duration shutdownTimeout
) {
    public TimerLimits {
        if (maxScheduled <= 0) {
            throw new IllegalArgumentException("maxScheduled must be positive");
        }
        Deadline.positiveNanos(shutdownTimeout);
    }

    public static TimerLimits of(int maxScheduled) {
        return new TimerLimits(maxScheduled, Duration.ofSeconds(5));
    }
}
