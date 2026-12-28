package me.blueslime.meteor.standalone.core;

import me.blueslime.meteor.configuration.api.ConfigurationDefinition;
import me.blueslime.meteor.configuration.runtime.ConfigurationHandle;
import me.blueslime.meteor.configuration.yaml.YamlFiles;
import me.blueslime.meteor.container.api.ServiceRegistry;
import me.blueslime.meteor.core.api.*;
import me.blueslime.meteor.core.concurrency.TaskExecutor;
import me.blueslime.meteor.core.logging.MeteorLogger;
import me.blueslime.meteor.core.time.TimerScheduler;
import me.blueslime.meteor.platforms.api.Platform;
import me.blueslime.meteor.platforms.api.scheduler.PlatformScheduler;
import me.blueslime.meteor.platforms.runtime.PlatformRuntime;
import me.blueslime.meteor.standalone.events.StandaloneEvents;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.util.*;

/** Borrowed host infrastructure for trusted application features. No global singleton. */
public final class StandaloneContext {
    private final StandalonePaths paths;
    private final StandaloneSettings settings;
    private final MeteorVersion meteorVersion;
    private final PlatformRuntime platform;
    private final TaskExecutor io, cpu;
    private final TimerScheduler timers;
    private final StandaloneEvents events;
    private final MeteorLogger logger;
    private final Map<NamespacedKey, ConfigurationHandle<?>> configurations = new LinkedHashMap<>();
    private final Set<Path> files = new HashSet<>();
    private boolean sealed;

    StandaloneContext(
        StandalonePaths paths,
        StandaloneSettings settings,
        MeteorVersion meteorVersion,
        PlatformRuntime platform,
        TaskExecutor io,
        TaskExecutor cpu,
        TimerScheduler timers,
        StandaloneEvents events,
        MeteorLogger logger
    ) {
        this.paths = paths;
        this.settings = settings;
        this.meteorVersion = meteorVersion;
        this.platform = platform;
        this.io = io;
        this.cpu = cpu;
        this.timers = timers;
        this.events = events;
        this.logger = logger;
    }

    public StandalonePaths paths() {
        return paths;
    }

    public StandaloneSettings settings() {
        return settings;
    }

    public MeteorVersion meteorVersion() {
        return meteorVersion;
    }

    public Platform platform() {
        return platform;
    }

    public ServiceRegistry services() {
        return platform.services();
    }

    public PlatformScheduler scheduler() {
        return platform.scheduler();
    }

    public TaskExecutor io() {
        return io;
    }

    public TaskExecutor cpu() {
        return cpu;
    }

    public TimerScheduler timers() {
        return timers;
    }

    public StandaloneEvents events() {
        return events;
    }

    public MeteorLogger logger() {
        return logger;
    }

    /**
     * One host-owned application configuration per ID and relative file. Explicitly initialize it
     * before use.
     */
    public synchronized <T> ConfigurationHandle<T> openConfiguration(
        NamespacedKey id,
        Path relative,
        ConfigurationDefinition<T> definition
    )
        throws IOException {
        if (sealed) {
            throw new IllegalStateException("Standalone configurations sealed");
        }
        var file = paths.resolve(relative);
        if (file.equals(paths.root().resolve("meteor.yml"))) {
            throw new IllegalArgumentException("Bootstrap configuration is restart-only");
        }
        if (configurations.containsKey(id) || files.contains(file)) {
            throw new IllegalArgumentException("Configuration already opened");
        }
        var handle = new ConfigurationHandle<>(
            id,
            YamlFiles.source(file),
            definition,
            Clock.systemUTC(),
            events.integrationBus()
        );
        configurations.put(id, handle);
        files.add(file);
        return handle;
    }

    synchronized void sealConfigurations() {
        sealed = true;
    }

    void closeConfigurations() {
        List<ConfigurationHandle<?>> copy;
        synchronized (this) {
            sealed = true;
            copy = new ArrayList<>(configurations.values());
        }
        for (var handle : copy.reversed()) {
            handle.close();
        }
        synchronized (this) {
            configurations.clear();
            files.clear();
        }
    }
}
