package me.blueslime.meteor.sponge.core;

import me.blueslime.meteor.platforms.api.scheduler.*;
import org.junit.jupiter.api.Test;
import java.time.Duration;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;

class SpongeDispatchTest {
    static final class Port implements SpongeDispatch.Port {
        boolean main;
        long ticks;
        Runnable task;
        boolean cancelled;

        public boolean onMainThread() {
            return main;
        }

        public SchedulerDispatch.Ticket submit(long ticks, Runnable task) {
            this.ticks = ticks;
            this.task = task;
            return () -> cancelled = true;
        }
    }

    @Test
    void explicitTicksAndNativeThreadGuard() {
        var port = new Port();
        var adapter = new SpongeDispatch(port);
        var executions = new AtomicInteger();
        var failures = new AtomicReference<Throwable>();
        var target = ExecutionTarget.global();
        assertTrue(adapter.supports(target, ScheduleDelay.ticks(4)));
        assertFalse(adapter.supports(target, ScheduleDelay.wallTime(Duration.ofMillis(50))));
        assertFalse(
            adapter.supports(
                ExecutionTarget.entity(java.util.UUID.randomUUID()),
                ScheduleDelay.immediate()
            )
        );
        adapter.dispatch(
            target,
            ScheduleDelay.ticks(4),
            executions::incrementAndGet,
            failures::set
        );
        assertEquals(4, port.ticks);
        port.task.run();
        assertEquals(0, executions.get());
        assertInstanceOf(IllegalStateException.class, failures.get());
        port.main = true;
        assertTrue(adapter.isOn(target));
        var ticket = adapter.dispatch(
            target,
            ScheduleDelay.immediate(),
            executions::incrementAndGet,
            failures::set
        );
        port.task.run();
        assertEquals(1, executions.get());
        ticket.cancel();
        assertTrue(port.cancelled);
    }
}
