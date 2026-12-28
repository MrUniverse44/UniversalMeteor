package me.blueslime.meteor.platforms.runtime.extensions;

import me.blueslime.meteor.platforms.api.scheduler.ExecutionTarget;
import me.blueslime.meteor.platforms.api.scheduler.ScheduledTask;

/**
 * Passive control handle for reloadable extensions. No raw completion stage or unmanaged
 * continuations: execute follow-up work inside the guarded body.
 */
public interface OwnedPlatformWork {
    long id();

    ExecutionTarget target();

    ScheduledTask.State state();

    boolean cancel();
}
