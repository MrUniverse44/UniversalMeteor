package me.blueslime.meteor.core.time;

/** Repetitions never overlap within an individual registration. */
public enum RepeatMode {
    /** Wait the configured interval after a successful execution retires. */
    FIXED_DELAY,
    /** Maintain a monotonic cadence. Skip elapsed ticks rather than replaying them in a burst. */
    FIXED_RATE_SKIP_MISSED
}
