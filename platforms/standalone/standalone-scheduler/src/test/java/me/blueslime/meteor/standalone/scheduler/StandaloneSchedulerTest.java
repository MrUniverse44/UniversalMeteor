package me.blueslime.meteor.standalone.scheduler;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.core.concurrency.*;
import me.blueslime.meteor.platforms.api.scheduler.*;
import me.blueslime.meteor.platforms.scheduler.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class StandaloneSchedulerTest {
    static final NamespacedKey OWNER = NamespacedKey.parse("test:scheduler");

    static <T> T value(ScheduledTask<T> task) throws Exception {
        return task.result().toCompletableFuture().get(3, TimeUnit.SECONDS);
    }

    @Test
    void globalSinglePlatformLaneAndAsyncVirtualWorkers() throws Exception {
        try (var io = TaskExecutor.io("test", TaskLimits.of(4, 16));
            var scheduler = StandaloneSchedulers.create(OWNER, io, SchedulerLimits.of(16, 8));
            var scope = scheduler.openScope(OWNER)) {
            var ids = new ArrayList<Long>();
            var order = new ArrayList<Integer>();
            var calls = new ArrayList<ScheduledTask<Void>>();
            for (int i = 0; i < 5; i++) {
                int n = i;
                calls.add(
                    scope.submit(
                        ExecutionTarget.global(),
                        c -> {
                            assertTrue(scheduler.isOn(ExecutionTarget.global()));
                            assertFalse(scheduler.isOn(ExecutionTarget.async()));
                            assertFalse(Thread.currentThread().isVirtual());
                            ids.add(Thread.currentThread().threadId());
                            order.add(n);
                            return null;
                        }
                    )
                );
            }
            for (var task : calls) {
                value(task);
            }
            assertEquals(List.of(0, 1, 2, 3, 4), order);
            assertEquals(1, new HashSet<>(ids).size());
            assertTrue(
                (Boolean) value(
                    scope.submit(
                        ExecutionTarget.async(),
                        c -> Thread.currentThread().isVirtual()
                            && scheduler.isOn(
                                ExecutionTarget.async()
                            )
                    )
                )
            );
            assertFalse(scheduler.isOn(ExecutionTarget.global()));
        }
    }

    @Test
    void noTickRegionEntityFallbackAndQueuedDelayCancellation() throws Exception {
        try (var io = TaskExecutor.io("test", TaskLimits.of(4, 16));
            var scheduler = StandaloneSchedulers.create(OWNER, io, SchedulerLimits.of(16, 8));
            var scope = scheduler.openScope(OWNER)) {
            assertFalse(scheduler.supports(ExecutionTarget.global(), ScheduleDelay.ticks(1)));
            assertFalse(
                scheduler.supports(
                    ExecutionTarget.entity(UUID.randomUUID()),
                    ScheduleDelay.immediate()
                )
            );
            assertFalse(
                scheduler.supports(
                    ExecutionTarget.Region.fromBlock(
                        NamespacedKey.parse("world:test"),
                        0,
                        0
                    ),
                    ScheduleDelay.immediate()
                )
            );
            var delayed = scope.schedule(
                ExecutionTarget.global(),
                ScheduleDelay.wallTime(Duration.ofDays(1)),
                c -> {
                    fail("late");
                    return null;
                }
            );
            assertTrue(delayed.cancel());
            assertEquals(ScheduledTask.State.CANCELLED, delayed.state());
            assertEquals(0, scope.outstanding());
            assertTrue((Boolean) value(scope.submit(ExecutionTarget.global(), c -> true)));
        }
    }

    @Test
    void runningGlobalWorkBlocksShutdownWithoutInterruption() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var io = TaskExecutor.io("test", TaskLimits.of(4, 16))) {
            var scheduler = StandaloneSchedulers.create(
                OWNER,
                io,
                new SchedulerLimits(8, 8, Duration.ofMillis(50))
            );
            var scope = scheduler.openScope(OWNER);
            var task = scope.submit(
                ExecutionTarget.global(),
                c -> {
                    entered.countDown();
                    release.await();
                    assertFalse(Thread.currentThread().isInterrupted());
                    return null;
                }
            );
            try {
                assertTrue(entered.await(3, TimeUnit.SECONDS));
                assertThrows(SchedulerShutdownException.class, scheduler::close);
                assertEquals(ScheduledTask.State.CANCELLING, task.state());
            } finally {
                release.countDown();
                assertTrue(scope.awaitIdle(Duration.ofSeconds(3)));
                scheduler.close();
            }
            assertEquals(ScheduledTask.State.CANCELLED, task.state());
        }
    }
}
