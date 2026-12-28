package me.blueslime.meteor.platforms.api.scheduler;

import java.time.Duration;
import java.util.Objects;

/** No implicit conversion between game ticks and real time. */
public sealed interface ScheduleDelay permits ScheduleDelay.WallTime, ScheduleDelay.Ticks {
    record WallTime(
        Duration value
    ) implements ScheduleDelay {
        public WallTime {
            Objects.requireNonNull(value);
            if (value.isNegative()) {
                throw new IllegalArgumentException("Negative wall-time delay");
            }
            value.toNanos(); // reject delays outside scheduler's representable range
        }
    }

    record Ticks(
        long value
    ) implements ScheduleDelay {
        public Ticks {
            if (value < 0) {
                throw new IllegalArgumentException("Negative tick delay");
            }
        }
    }

    default boolean isZero() {
        return switch (this) {
        case WallTime(var value) -> value.isZero();
        case Ticks(var value) -> value == 0;
        };
    }

    static WallTime immediate() {
        return new WallTime(Duration.ZERO);
    }

    static WallTime wallTime(Duration delay) {
        return new WallTime(delay);
    }

    static Ticks ticks(long ticks) {
        return new Ticks(ticks);
    }
}
