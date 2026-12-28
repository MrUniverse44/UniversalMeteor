package me.blueslime.meteor.core.time;

import java.time.Duration;
import java.util.Objects;

/** Relative, monotonic time budget. Comparing differences tolerates nanoTime wraparound. */
public final class Deadline {
    private final Ticker ticker;
    private final long start;
    private final long budget;

    private Deadline(Ticker ticker, long budget) {
        this.ticker = ticker;
        this.budget = budget;
        this.start = ticker.readNanos();
    }

    public static Deadline after(Duration duration) {
        return after(duration, Ticker.system());
    }

    public static Deadline after(Duration duration, Ticker ticker) {
        return new Deadline(Objects.requireNonNull(ticker, "ticker"), nanos(duration));
    }

    public Duration budget() {
        return Duration.ofNanos(budget);
    }

    public long remainingNanos() {
        long elapsed = ticker.readNanos() - start;
        // Negative difference indicates a broken ticker or more than Long.MAX_VALUE ns elapsed.
        if (elapsed < 0 || elapsed >= budget) {
            return 0;
        }
        return budget - elapsed;
    }

    public Duration remaining() {
        return Duration.ofNanos(remainingNanos());
    }

    public boolean isExpired() {
        return remainingNanos() == 0;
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

    static long positiveNanos(Duration duration) {
        long nanos = nanos(duration);
        if (nanos == 0) {
            throw new IllegalArgumentException("Duration must be positive");
        }
        return nanos;
    }
}
