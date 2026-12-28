package me.blueslime.meteor.platforms.runtime.host;

import me.blueslime.meteor.container.api.ServiceRegistry;
import me.blueslime.meteor.core.api.MeteorVersion;
import me.blueslime.meteor.core.concurrency.TaskExecutor;
import me.blueslime.meteor.core.events.EventBus;
import me.blueslime.meteor.core.logging.MeteorLogger;
import me.blueslime.meteor.core.time.TimerScheduler;
import me.blueslime.meteor.platforms.api.Platform;
import me.blueslime.meteor.platforms.api.scheduler.PlatformScheduler;
import java.nio.file.Path;

/** Trusted native host composition only. Extensions should use their scoped session. */
public record HostContext(
    Platform platform,
    ServiceRegistry services,
    PlatformScheduler scheduler,
    EventBus events,
    TaskExecutor io,
    TaskExecutor cpu,
    TimerScheduler timers,
    MeteorLogger logger,
    Path dataDirectory,
    MeteorVersion meteorVersion,
    HostOptions options
) {}
