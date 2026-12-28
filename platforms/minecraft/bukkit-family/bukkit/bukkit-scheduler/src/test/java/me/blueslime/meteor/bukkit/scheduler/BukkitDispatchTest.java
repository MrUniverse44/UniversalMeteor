package me.blueslime.meteor.bukkit.scheduler;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.core.concurrency.*;
import me.blueslime.meteor.platforms.api.scheduler.*;
import me.blueslime.meteor.platforms.scheduler.SchedulerLimits;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class BukkitDispatchTest {
    static class Port implements BukkitDispatchPort {
        record Pending(
            long ticks,
            Runnable run,
            AtomicBoolean cancelled
        ) {}

        List<Pending> tasks = new CopyOnWriteArrayList<>();
        boolean main, enabled = true, available = true;
        int nativeReads;

        public boolean primaryThread() {
            return main;
        }

        public boolean enabled() {
            return enabled;
        }

        public boolean available(ExecutionTarget target) {
            assertTrue(main, "native access off primary");
            nativeReads++;
            return available;
        }

        public SchedulerDispatch.Ticket enqueue(long ticks, Runnable work) {
            var task = new Pending(ticks, work, new AtomicBoolean());
            tasks.add(task);
            return () -> task.cancelled.set(true);
        }

        void run(int index) {
            main = true;
            try {
                tasks.get(index).run.run();
            } finally {
                main = false;
            }
        }
    }

    @Test
    void nativeTargetAndExactTicksNoWallTimeFallback() throws Exception {
        var port = new Port();
        var dispatch = new BukkitDispatch(port);
        var target = ExecutionTarget.entity(UUID.randomUUID());
        var ran = new AtomicBoolean();
        dispatch.dispatch(
            target,
            ScheduleDelay.ticks(5),
            () -> ran.set(dispatch.isOn(target)),
            error -> fail(error)
        );
        assertEquals(5, port.tasks.getFirst().ticks);
        assertEquals(0, port.nativeReads);
        assertFalse(dispatch.isOn(target));
        port.run(0);
        assertTrue(ran.get());
        assertFalse(dispatch.supports(target, ScheduleDelay.wallTime(Duration.ofMillis(50))));
        assertFalse(dispatch.supports(ExecutionTarget.async(), ScheduleDelay.immediate()));
    }

    @Test
    void missingEntityDisabledAndOffMainReject() {
        var port = new Port();
        var dispatch = new BukkitDispatch(port);
        var reason = new AtomicReference<Throwable>();
        dispatch.dispatch(
            ExecutionTarget.entity(UUID.randomUUID()),
            ScheduleDelay.immediate(),
            () -> fail("retired"),
            reason::set
        );
        port.available = false;
        port.run(0);
        assertInstanceOf(CancellationException.class, reason.get());
        port.enabled = false;
        assertThrows(
            CancellationException.class,
            () -> dispatch.dispatch(
                ExecutionTarget.global(),
                ScheduleDelay.immediate(),
                () -> {},
                reason::set
            )
        );
    }

    @Test
    void managedCancellationAndVirtualWorker() {
        var port = new Port();
        var id = NamespacedKey.parse("test:owner");
        try (var io = TaskExecutor.io("bukkit-test", TaskLimits.of(2, 8));
            var scheduler = BukkitSchedulers.create(port, id, io, SchedulerLimits.of(8, 4));
            var scope = scheduler.openScope(id)) {
            var nativeTask = scope.execute(ExecutionTarget.global(), () -> fail("late"));
            scope.shutdown();
            port.run(0);
            assertEquals(ScheduledTask.State.CANCELLED, nativeTask.state());
            assertTrue(port.tasks.getFirst().cancelled.get());
            try (var other = scheduler.openScope(id)) {
                var task = other.submit(
                    ExecutionTarget.async(),
                    c -> Thread.currentThread().isVirtual()
                );
                assertTrue(task.result().toCompletableFuture().get(3, TimeUnit.SECONDS));
            }
        } catch (Exception ex) {
            throw new AssertionError(ex);
        }
    }

    @Test
    void regionValidationAndNoImplicitLoading() {
        var port = new Port();
        var dispatch = new BukkitDispatch(port);
        var target = ExecutionTarget.Region.fromBlock(NamespacedKey.parse("minecraft:world"), -1, 31);
        var rejected = new AtomicBoolean();
        dispatch.dispatch(
            target,
            ScheduleDelay.ticks(0),
            () -> fail("missing chunk"),
            e -> rejected.set(true)
        );
        port.available = false;
        port.run(0);
        assertTrue(rejected.get());
    }
}
