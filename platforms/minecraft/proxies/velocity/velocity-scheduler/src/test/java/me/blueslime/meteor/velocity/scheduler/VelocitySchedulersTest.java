package me.blueslime.meteor.velocity.scheduler;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.core.concurrency.*;
import me.blueslime.meteor.platforms.api.scheduler.*;
import me.blueslime.meteor.platforms.scheduler.*;
import java.time.Duration;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class VelocitySchedulersTest {
    final NamespacedKey owner = NamespacedKey.parse("test:proxy");

    @Test
    void defaultAsyncUsesVirtualAndNoGlobalOrTicks() throws Exception {
        try (var io = TaskExecutor.io("velocity-test", TaskLimits.of(2, 8));
            var scheduler = VelocitySchedulers.virtual(owner, io, SchedulerLimits.of(8, 4));
            var scope = scheduler.openScope(owner)) {
            assertFalse(scheduler.supports(ExecutionTarget.global(), ScheduleDelay.immediate()));
            assertFalse(scheduler.supports(ExecutionTarget.async(), ScheduleDelay.ticks(1)));
            assertThrows(
                UnsupportedOperationException.class,
                () -> scope.execute(
                    ExecutionTarget.global(),
                    () -> fail("fabricated global thread")
                )
            );
            assertTrue(
                scope.submit(
                    ExecutionTarget.async(),
                    c -> Thread.currentThread().isVirtual()
                        && scheduler.isOn(ExecutionTarget.async())
                )
                    .result()
                    .toCompletableFuture()
                    .get(3, TimeUnit.SECONDS)
            );
        }
    }

    @Test
    void nativeDelayAndCancellationBeforeCallback() {
        var call = new AtomicReference<Runnable>();
        var delay = new AtomicReference<Duration>();
        var cancelled = new AtomicBoolean();
        var dispatcher = new VelocityNativeDispatch(
            (d, r) -> {
                delay.set(d);
                call.set(r);
                return () -> cancelled.set(true);
            }
        );
        var ticket = dispatcher.dispatch(
            ExecutionTarget.async(),
            ScheduleDelay.wallTime(Duration.ofMillis(250)),
            () -> fail("late"),
            e -> fail(e)
        );
        assertEquals(Duration.ofMillis(250), delay.get());
        ticket.cancel();
        assertTrue(cancelled.get());
        call.get().run();
        assertFalse(dispatcher.isOn(ExecutionTarget.async()));
    }

    @Test
    void runningNativeWorkNotInterruptedAndAffinityRestored() throws Exception {
        var call = new AtomicReference<Runnable>();
        var cancelled = new AtomicBoolean();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var dispatcher = new VelocityNativeDispatch(
            (d, r) -> {
                call.set(r);
                return () -> cancelled.set(true);
            }
        );
        var ticket = dispatcher.dispatch(
            ExecutionTarget.async(),
            ScheduleDelay.immediate(),
            () -> {
                assertTrue(dispatcher.isOn(ExecutionTarget.async()));
                entered.countDown();
                try {
                    release.await();
                    assertFalse(Thread.currentThread().isInterrupted());
                } catch (InterruptedException ex) {
                    throw new AssertionError(ex);
                }
            },
            e -> fail(e)
        );
        var t = Thread.ofPlatform()
            .start(
                () -> {
                    call.get().run();
                    assertFalse(dispatcher.isOn(ExecutionTarget.async()));
                }
            );
        try {
            assertTrue(entered.await(3, TimeUnit.SECONDS));
            ticket.cancel();
            assertFalse(cancelled.get());
        } finally {
            release.countDown();
            t.join(3000);
        }
    }
}
