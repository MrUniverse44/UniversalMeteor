package me.blueslime.meteor.hytale.core;

import me.blueslime.meteor.platforms.api.scheduler.*;
import me.blueslime.meteor.core.api.NamespacedKey;
import org.junit.jupiter.api.Test;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;

class HytaleDispatchTest {
    static final class Lane implements HytaleDispatch.Lane {
        boolean owner = true, alive = true;
        Runnable task;

        public Object identity() {
            return this;
        }

        public boolean alive() {
            return alive;
        }

        public boolean onThread() {
            return owner;
        }

        public void execute(Runnable action) {
            task = action;
        }
    }

    private static ExecutionTarget target() {
        return new ExecutionTarget.Region(
            NamespacedKey.of("hytale", UUID.randomUUID().toString()),
            2,
            3
        );
    }

    @Test
    void generationAndOwnerGuard() throws Exception {
        var old = new Lane();
        var current = new AtomicReference<>(old);
        var target = target();
        var done = new AtomicInteger();
        try (var dispatch = new HytaleDispatch(id -> current.get(), Duration.ofSeconds(3))) {
            assertTrue(dispatch.supports(target, ScheduleDelay.immediate()));
            assertFalse(dispatch.supports(target, ScheduleDelay.ticks(1)));
            assertFalse(dispatch.supports(ExecutionTarget.global(), ScheduleDelay.immediate()));
            assertFalse(
                dispatch.supports(
                    new ExecutionTarget.Region(
                        NamespacedKey.parse("minecraft:world"),
                        0,
                        0
                    ),
                    ScheduleDelay.immediate()
                )
            );
            var error = new CompletableFuture<Throwable>();
            dispatch.dispatch(
                target,
                ScheduleDelay.immediate(),
                done::incrementAndGet,
                error::complete
            );
            current.set(new Lane());
            old.task.run();
            assertInstanceOf(RejectedExecutionException.class, error.get(1, TimeUnit.SECONDS));
            assertEquals(0, done.get());
            dispatch.dispatch(
                target,
                ScheduleDelay.immediate(),
                done::incrementAndGet,
                ex -> fail(ex)
            );
            current.get().task.run();
            assertEquals(1, done.get());
        }
    }

    @Test
    void deadlineAndCancellationFenceLateCallbacks() throws Exception {
        var lane = new Lane();
        var done = new AtomicInteger();
        try (var dispatch = new HytaleDispatch(id -> lane, Duration.ofMillis(50))) {
            var error = new CompletableFuture<Throwable>();
            dispatch.dispatch(
                target(),
                ScheduleDelay.immediate(),
                done::incrementAndGet,
                error::complete
            );
            assertInstanceOf(TimeoutException.class, error.get(2, TimeUnit.SECONDS));
            lane.task.run();
            assertEquals(0, done.get());
            var another = new CompletableFuture<Throwable>();
            var ticket = dispatch.dispatch(
                target(),
                ScheduleDelay.immediate(),
                done::incrementAndGet,
                another::complete
            );
            ticket.cancel();
            lane.task.run();
            assertEquals(0, done.get());
            assertFalse(another.isDone());
        }
    }

    @Test
    void referralIsExplicitAndPayloadFree() {
        var allowed = new HytaleWorldAccess.Endpoint("LOBBY.example.com", 5520);
        assertEquals("lobby.example.com", allowed.host());
        assertThrows(
            IllegalArgumentException.class,
            () -> new HytaleWorldAccess.Endpoint("https://host", 5520)
        );
        assertThrows(
            IllegalArgumentException.class,
            () -> new HytaleWorldAccess.Endpoint("host", 65536)
        );
        var access = new HytaleWorldAccess(() -> null, Set.of(allowed));
        assertThrows(
            SecurityException.class,
            () -> access.refer(
                UUID.randomUUID(),
                UUID.randomUUID(),
                new HytaleWorldAccess.Endpoint("elsewhere", 5520)
            )
        );
        assertThrows(IllegalStateException.class, () -> access.snapshot(UUID.randomUUID()));
    }
}
