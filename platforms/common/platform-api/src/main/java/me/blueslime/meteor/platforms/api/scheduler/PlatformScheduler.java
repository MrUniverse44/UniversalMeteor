package me.blueslime.meteor.platforms.api.scheduler;

import me.blueslime.meteor.core.api.NamespacedKey;
import java.time.Duration;

/** Scheduler contract shared by adapters and plugin modules. */
public interface PlatformScheduler extends AutoCloseable {
    boolean supports(ExecutionTarget target, ScheduleDelay delay);

    /** True only when the adapter can assert the exact target's affinity. */
    boolean isOn(ExecutionTarget target);

    SchedulerScope openScope(NamespacedKey owner);

    int outstanding();

    void shutdown();

    boolean awaitIdle(Duration timeout) throws InterruptedException;

    @Override
    void close();
}
