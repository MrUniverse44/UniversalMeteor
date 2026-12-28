package me.blueslime.meteor.platforms.scheduler;

import java.time.Duration;
import java.util.Objects;

public record SchedulerLimits(
    int maxOutstanding,
    int maxPerScope,
    Duration shutdownTimeout
) {
    public SchedulerLimits {
        if (maxOutstanding <= 0 || maxPerScope <= 0 || maxPerScope > maxOutstanding) {
            throw new IllegalArgumentException("Invalid scheduler limits");
        }
        Objects.requireNonNull(shutdownTimeout);
        if (shutdownTimeout.isNegative() || shutdownTimeout.isZero()) {
            throw new IllegalArgumentException("Invalid shutdown timeout");
        }
        shutdownTimeout.toNanos();
    }

    public static SchedulerLimits of(int maxOutstanding, int maxPerScope) {
        return new SchedulerLimits(maxOutstanding, maxPerScope, Duration.ofSeconds(5));
    }
}
