package me.blueslime.meteor.core.time;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

/** Explicit injectable wall time and monotonic budget time, with distinct semantics. */
public record TimeSource(
    Clock clock,
    Ticker ticker
) {
    public TimeSource {
        Objects.requireNonNull(clock, "clock");
        Objects.requireNonNull(ticker, "ticker");
    }

    public static TimeSource system() {
        return new TimeSource(Clock.systemUTC(), Ticker.system());
    }

    public Instant now() {
        return clock.instant();
    }

    public Deadline deadline(Duration duration) {
        return Deadline.after(duration, ticker);
    }
}
