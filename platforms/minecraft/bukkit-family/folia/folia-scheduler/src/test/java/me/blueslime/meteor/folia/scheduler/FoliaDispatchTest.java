package me.blueslime.meteor.folia.scheduler;

import me.blueslime.meteor.platforms.api.scheduler.*;
import me.blueslime.meteor.core.api.NamespacedKey;
import org.junit.jupiter.api.Test;
import java.util.UUID;
import java.util.concurrent.atomic.*;
import java.util.function.Consumer;
import static org.junit.jupiter.api.Assertions.*;

class FoliaDispatchTest {
    @Test
    void noFallbackAndRetirement() {
        var target = ExecutionTarget.entity(UUID.randomUUID());
        AtomicReference<Runnable> callback = new AtomicReference<>();
        AtomicReference<Consumer<Throwable>> reject = new AtomicReference<>();
        AtomicBoolean owned = new AtomicBoolean(),
            ran = new AtomicBoolean(),
            failed = new AtomicBoolean();
        FoliaDispatch dispatch = new FoliaDispatch(
            new FoliaDispatch.Port() {
                public boolean owns(ExecutionTarget t) {
                    return owned.get() && target.equals(t);
                }

                public SchedulerDispatch.Ticket enqueue(
                    ExecutionTarget t,
                    long ticks,
                    Runnable work,
                    Consumer<Throwable> r
                ) {
                    assertEquals(target, t);
                    assertEquals(4, ticks);
                    callback.set(work);
                    reject.set(r);
                    return () -> {};
                }
            }
        );
        dispatch.dispatch(
            target,
            ScheduleDelay.ticks(4),
            () -> ran.set(true),
            e -> failed.set(true)
        );
        callback.get().run();
        assertFalse(ran.get());
        assertTrue(failed.get());
        assertFalse(
            dispatch.supports(target, ScheduleDelay.wallTime(java.time.Duration.ofSeconds(1)))
        );
        owned.set(true);
        assertTrue(dispatch.isOn(target));
        assertFalse(dispatch.isOn(ExecutionTarget.global()));
    }
}
