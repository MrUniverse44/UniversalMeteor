package me.blueslime.meteor.testkit;

import java.time.Duration;
import java.util.Objects;
import java.util.function.BooleanSupplier;

/** Monotonic bounded test wait, with useful failure rather than unbounded sleeps. */
public final class Await {
    private Await() {}

    public static void until(Duration timeout, BooleanSupplier condition)
        throws InterruptedException {
        Objects.requireNonNull(condition);
        long ns = timeout.toNanos(), start = System.nanoTime();
        if (ns < 0) {
            throw new IllegalArgumentException("Timeout");
        }
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() - start >= ns) {
                throw new AssertionError("Condition not reached within " + timeout);
            }
            Thread.sleep(5);
        }
    }
}
