package me.blueslime.meteor.testkit;

import java.time.*;
import java.util.concurrent.atomic.AtomicLong;

/** Test clock pairing injectable wall time and monotonic lease time. */
public final class ManualClock extends Clock {
    private final Instant epoch;
    private final ZoneId zone;
    private final AtomicLong elapsed;

    public ManualClock(Instant start) {
        this(start, ZoneOffset.UTC, new AtomicLong());
    }

    private ManualClock(Instant start, ZoneId zone, AtomicLong elapsed) {
        epoch = start;
        this.zone = zone;
        this.elapsed = elapsed;
    }

    public void advance(Duration duration) {
        if (duration.isNegative()) {
            throw new IllegalArgumentException("Clock cannot move backward");
        }
        elapsed.updateAndGet(v -> Math.addExact(v, duration.toNanos()));
    }

    public long nanoTime() {
        return elapsed.get();
    }

    @Override
    public Instant instant() {
        return epoch.plusNanos(elapsed.get());
    }

    @Override
    public ZoneId getZone() {
        return zone;
    }

    @Override
    public Clock withZone(ZoneId zone) {
        return new ManualClock(epoch, zone, elapsed);
    }
}
