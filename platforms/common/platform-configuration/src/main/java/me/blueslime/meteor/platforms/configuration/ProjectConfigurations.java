package me.blueslime.meteor.platforms.configuration;

import me.blueslime.meteor.configuration.api.ConfigurationDefinition;
import me.blueslime.meteor.configuration.api.ConfigurationSource;
import me.blueslime.meteor.configuration.api.ReloadResult;
import me.blueslime.meteor.configuration.runtime.ConfigurationHandle;
import me.blueslime.meteor.container.api.ServiceKey;
import me.blueslime.meteor.container.api.RegistrationOptions;
import me.blueslime.meteor.container.api.RegistrationHandle;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.core.events.EventBus;
import me.blueslime.meteor.platforms.runtime.host.HostFeature;
import me.blueslime.meteor.platforms.runtime.host.ProjectPaths;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.util.*;
import java.util.function.Function;

/** Optional host service: one owner/writer per ID and file, no default format dependency. */
public final class ProjectConfigurations implements AutoCloseable {
    public static final NamespacedKey FEATURE = NamespacedKey.parse("meteor:configurations");
    private final ProjectPaths paths;
    private final Clock clock;
    private final EventBus events;
    private final Map<NamespacedKey, ConfigurationHandle<?>> configurations = new LinkedHashMap<>();
    private final Set<Path> files = new HashSet<>();
    private boolean sealed;

    public ProjectConfigurations(ProjectPaths paths, Clock clock, EventBus events) {
        this.paths = Objects.requireNonNull(paths);
        this.clock = Objects.requireNonNull(clock);
        this.events = events;
    }

    public ProjectPaths paths() {
        return paths;
    }

    /** Factory must be a pure path-to-source constructor and must use the given resolved path. */
    public synchronized <T> ConfigurationHandle<T> open(
        NamespacedKey id,
        Path relative,
        ConfigurationDefinition<T> definition,
        Function<Path, ? extends ConfigurationSource> source
    )
        throws IOException {
        if (sealed) {
            throw new IllegalStateException("Project configurations sealed");
        }
        Objects.requireNonNull(id);
        var file = paths.resolve(relative);
        if (configurations.containsKey(id) || files.contains(file)) {
            throw new IllegalArgumentException("Configuration already opened");
        }
        var handle = new ConfigurationHandle<>(id, source.apply(file), definition, clock, events);
        configurations.put(id, handle);
        files.add(file);
        return handle;
    }

    /** Reload each independently. Each handle retains its previous valid revision on failure. */
    public Map<NamespacedKey, ReloadResult<?>> reloadAll() {
        List<ConfigurationHandle<?>> copy;
        synchronized (this) {
            if (sealed) {
                throw new IllegalStateException("Project configurations sealed");
            }
            copy = List.copyOf(configurations.values());
        }
        var results = new LinkedHashMap<NamespacedKey, ReloadResult<?>>();
        for (var config : copy) {
            results.put(config.id(), config.reload());
        }
        return Collections.unmodifiableMap(results);
    }

    /**
     * Stop admitting new handles before worker shutdown. Existing handles remain usable until
     * close.
     */
    public synchronized void seal() {
        sealed = true;
    }

    @Override
    public void close() {
        List<ConfigurationHandle<?>> copy;
        synchronized (this) {
            sealed = true;
            copy = List.copyOf(configurations.values());
        }
        for (var config : copy.reversed()) {
            config.close();
        }
        synchronized (this) {
            configurations.clear();
            files.clear();
        }
    }

    public static HostFeature feature() {
        return HostFeature.of(
            FEATURE,
            context -> new HostFeature.Session() {
                final ProjectConfigurations registry = new ProjectConfigurations(
                    new ProjectPaths(context.dataDirectory()),
                    Clock.systemUTC(),
                    context.events()
                );
                RegistrationHandle<ProjectConfigurations> registration;

                @Override
                public void start() {
                    registration = context.services()
                        .register(
                            ServiceKey.of(ProjectConfigurations.class),
                            registry,
                            RegistrationOptions.ownedBy(this)
                        );
                }

                @Override
                public void quiesce() {
                    registry.seal();
                }

                @Override
                public void close() {
                    registry.close();
                    if (registration != null) {
                        registration.close();
                    }
                }
            }
        );
    }
}
