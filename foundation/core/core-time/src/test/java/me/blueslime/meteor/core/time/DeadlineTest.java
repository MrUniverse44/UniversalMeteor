package me.blueslime.meteor.core.time;

import org.junit.jupiter.api.Test;
import java.time.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.*;

class DeadlineTest {
    @Test
    void monotonicDeadlineTracksRemainingAndClampsAtZero() {
        var ticks = new AtomicLong(50);
        var deadline = Deadline.after(Duration.ofNanos(12), ticks::get);
        assertEquals(Duration.ofNanos(12), deadline.budget());
        assertEquals(12, deadline.remainingNanos());
        ticks.addAndGet(5);
        assertEquals(Duration.ofNanos(7), deadline.remaining());
        ticks.addAndGet(7);
        assertTrue(deadline.isExpired());
        ticks.incrementAndGet();
        assertEquals(Duration.ZERO, deadline.remaining());
    }

    @Test
    void supportsSignedNanoTimeWraparound() {
        var ticks = new AtomicLong(Long.MAX_VALUE - 3);
        var deadline = Deadline.after(Duration.ofNanos(10), ticks::get);
        ticks.addAndGet(5);
        assertEquals(5, deadline.remainingNanos());
        ticks.addAndGet(5);
        assertTrue(deadline.isExpired());
    }

    @Test
    void wallClockChangesDoNotAffectTimeout() {
        var wall = new AtomicReference<>(Instant.parse("2026-12-20T10:00:00Z"));
        var ticks = new AtomicLong(123);
        Clock clock = new Clock() {
            public ZoneId getZone() {
                return ZoneOffset.UTC;
            }

            public Clock withZone(ZoneId zone) {
                return Clock.fixed(instant(), zone);
            }

            public Instant instant() {
                return wall.get();
            }
        };
        var source = new TimeSource(clock, ticks::get);
        var deadline = source.deadline(Duration.ofSeconds(1));
        wall.set(wall.get().minusSeconds(3600));
        assertEquals(wall.get(), source.now());
        assertEquals(Duration.ofSeconds(1), deadline.remaining());
        ticks.addAndGet(1_000_000_000L);
        assertTrue(deadline.isExpired());
    }

    @Test
    void rejectsInvalidRangesAndAcceptsZero() {
        assertTrue(Deadline.after(Duration.ZERO).isExpired());
        assertThrows(IllegalArgumentException.class, () -> Deadline.after(Duration.ofNanos(-1)));
        assertThrows(
            IllegalArgumentException.class,
            () -> Deadline.after(Duration.ofDays(Long.MAX_VALUE / 86_400))
        );
        assertThrows(
            IllegalArgumentException.class,
            () -> new TimerLimits(0, Duration.ofSeconds(1))
        );
        assertThrows(IllegalArgumentException.class, () -> new TimerLimits(1, Duration.ZERO));
    }
}
