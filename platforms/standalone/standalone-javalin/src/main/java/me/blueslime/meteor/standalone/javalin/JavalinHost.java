package me.blueslime.meteor.standalone.javalin;

import io.javalin.Javalin;
import me.blueslime.meteor.container.api.ServiceRegistry;
import me.blueslime.meteor.core.api.MeteorIdentity;
import me.blueslime.meteor.core.api.MeteorVersion;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.core.logging.MeteorLogger;
import me.blueslime.meteor.platforms.api.Platform;
import me.blueslime.meteor.platforms.api.PlatformCapabilities;
import me.blueslime.meteor.platforms.api.PlatformDescriptor;
import me.blueslime.meteor.platforms.api.PlatformState;
import me.blueslime.meteor.platforms.api.scheduler.PlatformScheduler;
import me.blueslime.meteor.standalone.core.StandaloneContext;
import me.blueslime.meteor.standalone.core.StandaloneFeature;
import me.blueslime.meteor.standalone.core.StandaloneHost;
import me.blueslime.meteor.standalone.core.StandaloneSettings;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Embeddable Standalone HTTP platform.
 *
 * <p>The HTTP feature starts after all configured application features.
 * Closing the host drains HTTP before closing the services those routes use.
 */
public final class JavalinHost implements Platform, AutoCloseable {
    private final StandaloneHost standalone;
    private final ReentrantLock lifecycle = new ReentrantLock();
    private Thread shutdownHook;

    private JavalinHost(StandaloneHost standalone) {
        this.standalone = standalone;
    }

    public static Builder builder(MeteorIdentity identity, Path dataDirectory) {
        return new Builder(identity, dataDirectory);
    }

    @Override
    public PlatformDescriptor descriptor() {
        return standalone.descriptor();
    }

    @Override
    public PlatformCapabilities capabilities() {
        return standalone.capabilities();
    }

    @Override
    public PlatformScheduler scheduler() {
        return standalone.scheduler();
    }

    public PlatformState state() {
        return standalone.state();
    }

    public StandaloneContext context() {
        return standalone.context();
    }

    public ServiceRegistry services() {
        return standalone.services();
    }

    /**
     * Returns the native running Javalin instance for inspection and integration.
     * The host retains ownership of its start and stop operations.
     */
    public Javalin application() {
        return services().require(Javalin.class);
    }

    /**
     * Starts the application synchronously without installing a JVM shutdown hook.
     * Use {@link #close()} from the application's lifecycle controller.
     */
    public JavalinHost start() {
        enter();
        try {
            standalone.start();
            return this;
        } finally {
            lifecycle.unlock();
        }
    }

    /**
     * Starts an application entry point and installs a shutdown hook.
     * Repeated calls do not register additional hooks.
     */
    public JavalinHost startWithShutdownHook() {
        enter();
        try {
            standalone.start();
            if (shutdownHook == null) {
                var hook = Thread.ofPlatform()
                    .name(descriptor().identity().id() + "-shutdown")
                    .inheritInheritableThreadLocals(false)
                    .unstarted(this::close);

                try {
                    Runtime.getRuntime().addShutdownHook(hook);
                    shutdownHook = hook;
                } catch (RuntimeException | Error failure) {
                    try {
                        standalone.close();
                    } catch (RuntimeException | Error cleanup) {
                        failure.addSuppressed(cleanup);
                    }
                    throw failure;
                }
            }
            return this;
        } finally {
            lifecycle.unlock();
        }
    }

    @Override
    public void close() {
        enter();
        try {
            standalone.close();
            if (shutdownHook != null) {
                if (shutdownHook != Thread.currentThread()) {
                    try {
                        Runtime.getRuntime().removeShutdownHook(shutdownHook);
                    } catch (IllegalStateException ignored) {
                        // The JVM has already begun shutting down.
                    }
                }
                shutdownHook = null;
            }
        } finally {
            lifecycle.unlock();
        }
    }

    private void enter() {
        if (lifecycle.isHeldByCurrentThread() || !lifecycle.tryLock()) {
            throw new IllegalStateException("Concurrent/reentrant Javalin host lifecycle operation");
        }
    }

    public static final class Builder {
        private final MeteorIdentity identity;
        private final Path dataDirectory;
        private final List<StandaloneFeature> features = new ArrayList<>();
        private final List<JavalinFeature.Configuration> configurations = new ArrayList<>();
        private StandaloneSettings settings;
        private MeteorLogger logger;
        private MeteorVersion frameworkVersion = StandaloneHost.FRAMEWORK_VERSION;

        private Builder(MeteorIdentity identity, Path root) {
            this.identity = Objects.requireNonNull(identity);
            this.dataDirectory = Objects.requireNonNull(root);
        }

        public Builder bind(String host, int port) {
            Objects.requireNonNull(host);
            if (host.isBlank() || port < 0 || port > 65_535) {
                throw new IllegalArgumentException("Invalid HTTP bind address or port");
            }
            return configure((context, config) -> {
                config.jetty.host = host;
                config.jetty.port = port;
            });
        }

        /**
         * Adds a native Javalin configuration callback.
         * Callbacks are invoked in registration order during startup.
         *
         * <p>Example: {@code builder.configure((meteor, config) ->
         * config.routes.get("/health", ctx -> ctx.result("ok")))}.
         */
        public Builder configure(JavalinFeature.Configuration configuration) {
            configurations.add(Objects.requireNonNull(configuration));
            return this;
        }

        /**
         * Adds an application feature that must start before accepting HTTP requests.
         */
        public Builder feature(StandaloneFeature feature) {
            Objects.requireNonNull(feature);
            if (feature.id().equals(JavalinFeature.ID)) {
                throw new IllegalArgumentException("The Javalin host already owns the HTTP feature");
            }
            features.add(feature);
            return this;
        }

        public Builder settings(StandaloneSettings settings) {
            this.settings = Objects.requireNonNull(settings);
            return this;
        }

        public Builder logger(MeteorLogger logger) {
            this.logger = Objects.requireNonNull(logger);
            return this;
        }

        public Builder frameworkVersion(MeteorVersion version) {
            this.frameworkVersion = Objects.requireNonNull(version);
            return this;
        }

        public JavalinHost build() {
            List<JavalinFeature.Configuration> callbacks = List.copyOf(configurations);
            var builder = StandaloneHost.builder(identity, dataDirectory)
                .frameworkVersion(frameworkVersion);
            if (settings != null) {
                builder.settings(settings);
            }
            if (logger != null) {
                builder.logger(logger);
            }
            features.forEach(builder::feature);
            var dependencies = features.stream()
                .map(StandaloneFeature::id)
                .toArray(NamespacedKey[]::new);
            return new JavalinHost(
                builder.feature(
                    JavalinFeature.of(
                        (context, config) -> callbacks.forEach(callback -> callback.configure(context, config)),
                        dependencies
                    )
                ).build()
            );
        }
    }
}
