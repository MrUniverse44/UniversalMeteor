package me.blueslime.meteor.messaging.runtime;

import java.time.Duration;
import java.util.Objects;

public record MessagingLimits(
    int maxBytes,
    int parallelism,
    int maxInbound,
    int maxOutbound,
    int maxPending,
    int maxSubscriptions,
    int maxDedup,
    Duration dedupTtl,
    int attempts,
    Duration initialBackoff,
    Duration maxClockSkew,
    Duration shutdownTimeout
) {
    public MessagingLimits {
        if (maxBytes < 256
            || maxBytes > 8 * 1024 * 1024
            || parallelism < 1
            || parallelism > 256
            || maxInbound < parallelism
            || maxOutbound < parallelism
            || maxPending < 1
            || maxPending > 10000
            || maxSubscriptions < 1
            || maxDedup < 1
            || attempts < 1
            || attempts > 8) {
            throw new IllegalArgumentException("Invalid messaging limits");
        }
        Objects.requireNonNull(dedupTtl);
        Objects.requireNonNull(initialBackoff);
        Objects.requireNonNull(maxClockSkew);
        Objects.requireNonNull(shutdownTimeout);
        if (dedupTtl.isNegative()
            || dedupTtl.isZero()
            || dedupTtl.compareTo(Duration.ofMinutes(30)) > 0
            || initialBackoff.isNegative()
            || initialBackoff.toMillis() > 2000
            || maxClockSkew.isNegative()
            || maxClockSkew.compareTo(Duration.ofSeconds(30)) > 0
            || shutdownTimeout.isNegative()
            || shutdownTimeout.isZero()) {
            throw new IllegalArgumentException("Invalid messaging durations");
        }
    }

    public static MessagingLimits defaults() {
        return new MessagingLimits(
            1_048_576,
            8,
            256,
            256,
            128,
            256,
            4096,
            Duration.ofMinutes(2),
            3,
            Duration.ofMillis(50),
            Duration.ofSeconds(5),
            Duration.ofSeconds(10)
        );
    }
}
