package me.blueslime.meteor.core.time;

/**
 * Monotonic nanosecond source with an arbitrary origin (not a wall-clock timestamp).
 * Implementations must be thread-safe and allow signed long wraparound like System.nanoTime.
 */
@FunctionalInterface
public interface Ticker {
    long readNanos();

    static Ticker system() {
        return System::nanoTime;
    }
}
