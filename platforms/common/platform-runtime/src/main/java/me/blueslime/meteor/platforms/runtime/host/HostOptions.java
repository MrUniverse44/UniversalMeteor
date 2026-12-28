package me.blueslime.meteor.platforms.runtime.host;

import me.blueslime.meteor.core.concurrency.TaskLimits;
import me.blueslime.meteor.core.time.TimerLimits;
import java.time.Duration;
import java.util.Objects;

public record HostOptions(
    TaskLimits io,
    TaskLimits cpu,
    TimerLimits timers,
    Duration drainTimeout
) {
    public HostOptions {
        Objects.requireNonNull(io);
        Objects.requireNonNull(cpu);
        Objects.requireNonNull(timers);
        Objects.requireNonNull(drainTimeout);
        if (drainTimeout.isNegative() || drainTimeout.isZero()) {
            throw new IllegalArgumentException("Positive drain timeout required");
        }
        drainTimeout.toNanos();
    }

    public static HostOptions defaults() {
        var d = Duration.ofSeconds(5);
        return new HostOptions(
            new TaskLimits(16, 256, d),
            new TaskLimits(
                Math.max(1, Math.min(8, Runtime.getRuntime().availableProcessors())),
                64,
                d
            ),
            new TimerLimits(256, d),
            d
        );
    }
}
