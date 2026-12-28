package me.blueslime.meteor.core.concurrency;

import java.time.Duration;
import java.util.Objects;

/** Accepted work includes queued, executing and cancelling tasks until they actually retire. */
public record TaskLimits(
    int parallelism,
    int maxOutstanding,
    Duration shutdownTimeout
) {
    public TaskLimits {
        if (parallelism <= 0) {
            throw new IllegalArgumentException("parallelism must be positive");
        }
        if (maxOutstanding < parallelism) {
            throw new IllegalArgumentException("maxOutstanding must be >= parallelism");
        }
        nanos(shutdownTimeout);
        if (shutdownTimeout.isZero()) {
            throw new IllegalArgumentException("shutdownTimeout must be positive");
        }
    }

    public static TaskLimits of(int parallelism, int maxOutstanding) {
        return new TaskLimits(parallelism, maxOutstanding, Duration.ofSeconds(5));
    }

    static long nanos(Duration duration) {
        Objects.requireNonNull(duration, "duration");
        if (duration.isNegative()) {
            throw new IllegalArgumentException("Negative duration");
        }
        try {
            return duration.toNanos();
        } catch (ArithmeticException ex) {
            throw new IllegalArgumentException("Duration exceeds nanosecond range", ex);
        }
    }
}
