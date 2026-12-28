package me.blueslime.meteor.standalone.core;

import me.blueslime.meteor.container.api.ServiceRegistry;
import me.blueslime.meteor.core.api.*;
import me.blueslime.meteor.core.concurrency.TaskExecutor;
import me.blueslime.meteor.core.logging.MeteorLogger;
import me.blueslime.meteor.core.time.*;
import me.blueslime.meteor.platforms.api.*;
import me.blueslime.meteor.platforms.api.scheduler.*;
import me.blueslime.meteor.platforms.runtime.PlatformRuntime;
import me.blueslime.meteor.standalone.events.*;
import me.blueslime.meteor.standalone.scheduler.StandaloneSchedulers;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Embeddable host. Optional feature activation is layered over PlatformRuntime: all owned callbacks
 * drain before service/worker/loader resources and the data lease retire. Start/close are
 * control-caller operations, never native/worker callbacks.
 */
public final class StandaloneHost implements AutoCloseable, Platform {
    public static final MeteorVersion FRAMEWORK_VERSION = MeteorVersion.parse("4.0.0");
    private final PlatformDescriptor descriptor;
    private final Path requestedRoot;
    private final StandaloneSettings override;
    private final List<StandaloneFeature> plan;
    private final MeteorVersion frameworkVersion;
    private final MeteorLogger logger;
    private final StandaloneEvents events;
    private final ReentrantLock operation = new ReentrantLock();
    private final List<Active> activated = new ArrayList<>();
    private final PlatformCapabilities capabilities = PlatformCapabilities.empty();
    private volatile PlatformState state = PlatformState.NEW;
    private volatile StandaloneContext context;
    private StandalonePaths paths;
    private StandaloneSettings settings;
    private TaskExecutor io, cpu;
    private TimerScheduler timers;
    private PlatformScheduler scheduler;
    private PlatformRuntime platform;
    private boolean startupFailed, terminalFailure, closed;

    private static final class Active {
        final StandaloneFeature feature;
        final StandaloneFeature.Session session;
        boolean quiesced, released;

        Active(StandaloneFeature feature, StandaloneFeature.Session session) {
            this.feature = feature;
            this.session = session;
        }
    }

    private StandaloneHost(Builder builder) {
        descriptor = new PlatformDescriptor(
            builder.identity,
            PlatformType.STANDALONE,
            "UniversalMeteor Standalone",
            Runtime.version().toString()
        );
        requestedRoot = builder.root;
        override = builder.settings;
        plan = order(builder.features);
        frameworkVersion = builder.frameworkVersion;
        logger = builder.logger != null
            ? builder.logger
            : MeteorLogger.jul(
                builder.identity.id(),
                java.util.logging.Logger.getLogger(
                    "meteor." + builder.identity.id()
                )
            );
        events = new StandaloneEvents(
            failure -> logger.error("Standalone event callback failed", failure.cause())
        );
    }

    public static Builder builder(MeteorIdentity identity, Path root) {
        return new Builder(identity, root);
    }

    @Override
    public PlatformDescriptor descriptor() {
        return descriptor;
    }

    @Override
    public PlatformCapabilities capabilities() {
        return capabilities;
    }

    public PlatformState state() {
        return state;
    }

    public StandaloneEvents events() {
        return events;
    }

    public StandaloneContext context() {
        if (state != PlatformState.RUNNING) {
            throw new IllegalStateException("Standalone host not running: " + state);
        }
        return context;
    }

    @Override
    public PlatformScheduler scheduler() {
        return context().scheduler();
    }

    public ServiceRegistry services() {
        return context().services();
    }

    public List<NamespacedKey> featureOrder() {
        return plan.stream().map(StandaloneFeature::id).toList();
    }

    private void enter() {
        if (operation.isHeldByCurrentThread() || !operation.tryLock()) {
            throw new IllegalStateException("Concurrent/reentrant host lifecycle operation");
        }
    }

    private void transition(PlatformState next) {
        var previous = state;
        state = next;
        if (previous != next && !events.integrationBus().isClosed()) {
            events.integrationBus()
                .publish(
                    new StandaloneLifecycleEvent(
                        descriptor,
                        previous,
                        next,
                        Instant.now()
                    )
                );
        }
    }

    public StandaloneHost start() {
        enter();
        try {
            if (state == PlatformState.RUNNING) {
                return this;
            }
            if (state != PlatformState.NEW) {
                throw new IllegalStateException("Standalone host cannot restart: " + state);
            }
            transition(PlatformState.STARTING);
            try {
                paths = StandalonePaths.acquire(requestedRoot);
                settings = override != null
                    ? override
                    : StandaloneSettings.load(paths.resolve("meteor.yml")).value();
                io = TaskExecutor.io(descriptor.identity().id() + "-io", settings.io());
                cpu = TaskExecutor.cpu(descriptor.identity().id() + "-cpu", settings.cpu());
                timers = new TimerScheduler(
                    descriptor.identity().id() + "-timers",
                    io,
                    settings.timers()
                );
                scheduler = StandaloneSchedulers.create(
                    descriptor.identity().id(),
                    io,
                    settings.scheduler()
                );
                platform = PlatformRuntime.builder(descriptor, scheduler)
                    .capabilities(capabilities)
                    .borrowEvents(events.integrationBus())
                    .build();
                platform.start();
                context = new StandaloneContext(
                    paths,
                    settings,
                    frameworkVersion,
                    platform,
                    io,
                    cpu,
                    timers,
                    events,
                    logger
                );
                var services = context.services();
                services.register(Platform.class, platform);
                services.register(PlatformDescriptor.class, descriptor);
                services.register(PlatformScheduler.class, scheduler);
                services.register(MeteorLogger.class, logger);
                services.register(StandaloneSettings.class, settings);
                // Raw worker/timer scopes are host-only. Extensions use their managed session.
                for (var feature : plan) {
                    var session = Objects.requireNonNull(
                        feature.factory().create(context),
                        "Feature returned no session"
                    );
                    var active = new Active(feature, session);
                    activated.add(active);
                    session.start();
                }
                transition(PlatformState.RUNNING);
                return this;
            } catch (Throwable failure) {
                startupFailed = true;
                try {
                    stopInternal();
                } catch (RuntimeException cleanup) {
                    failure.addSuppressed(cleanup);
                }
                if (failure instanceof Error error) {
                    throw error;
                }
                throw new StandaloneStartupException("Standalone startup failed", failure);
            }
        } finally {
            operation.unlock();
        }
    }

    @Override
    public void close() {
        enter();
        try {
            if (!closed) {
                stopInternal();
            }
        } finally {
            operation.unlock();
        }
    }

    private void stopInternal() {
        transition(PlatformState.STOPPING);
        try {
            // Public event callbacks must retire before features they might access.
            events.shutdown();
            if (context != null) {
                context.sealConfigurations();
            }
            var timeout = settings == null ? java.time.Duration.ofSeconds(5) : settings.shutdownTimeout();
            if (!events.awaitIdle(timeout)) {
                throw new StandaloneShutdownException("Standalone event callbacks still active");
            }
            for (var item : activated.reversed()) {
                if (!item.quiesced) {
                    try {
                        item.session.quiesce();
                        item.quiesced = true;
                    } catch (Throwable ex) {
                        throw new StandaloneShutdownException(
                            "Feature did not quiesce: " + item.feature.id(),
                            ex
                        );
                    }
                }
            }
            // All feature admissions are now sealed. Stop any remaining trusted host work.
            if (scheduler != null) {
                scheduler.shutdown();
            }
            if (timers != null) {
                timers.shutdown();
            }
            if (io != null) {
                io.shutdown();
            }
            if (cpu != null) {
                cpu.shutdown();
            }
            if (scheduler != null && !scheduler.awaitIdle(timeout)) {
                throw new StandaloneShutdownException("Standalone scheduler still active");
            }
            if (timers != null) {
                timers.close();
            }
            if (io != null) {
                io.close();
            }
            if (cpu != null) {
                cpu.close();
            }
            for (var item : activated.reversed()) {
                if (!item.released) {
                    try {
                        item.session.close();
                        item.released = true;
                    } catch (Throwable ex) {
                        throw new StandaloneShutdownException(
                            "Feature cleanup failed: " + item.feature.id(),
                            ex
                        );
                    }
                }
            }
            if (context != null) {
                context.closeConfigurations();
            }
            if (platform != null) {
                try {
                    platform.close();
                } catch (RuntimeException ex) {
                    if (platform.state() == PlatformState.FAILED) {
                        terminalFailure = true;
                    }
                    throw ex;
                }
            } else if (scheduler != null) {
                scheduler.close();
            }
            if (paths != null) {
                paths.close();
            }
            transition(
                startupFailed || terminalFailure
                    ? PlatformState.FAILED
                    : PlatformState.STOPPED
            );
            events.close();
            activated.clear();
            context = null;
            closed = true;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            transition(PlatformState.BLOCKED);
            throw new StandaloneShutdownException("Host shutdown interrupted", ex);
        } catch (Exception ex) {
            transition(PlatformState.BLOCKED);
            if (ex instanceof StandaloneShutdownException blocked) {
                throw blocked;
            }
            throw new StandaloneShutdownException(
                "Standalone host resources not fully retired; retry close",
                ex
            );
        }
    }

    private static List<StandaloneFeature> order(List<StandaloneFeature> features) {
        if (features.size() > 256) {
            throw new IllegalArgumentException("Standalone feature limit");
        }
        var byId = new TreeMap<NamespacedKey, StandaloneFeature>();
        for (var feature : features) {
            if (byId.putIfAbsent(feature.id(), feature) != null) {
                throw new IllegalArgumentException("Duplicate feature: " + feature.id());
            }
        }
        for (var f : features) {
            for (var dependency : f.dependencies()) {
                if (!byId.containsKey(dependency)) {
                    throw new IllegalArgumentException("Missing feature dependency: " + dependency);
                }
            }
        }
        var done = new HashSet<NamespacedKey>();
        var result = new ArrayList<StandaloneFeature>();
        while (result.size() < features.size()) {
            boolean progress = false;
            for (var feature : byId.values()) {
                if (!done.contains(feature.id()) && done.containsAll(feature.dependencies())) {
                    done.add(feature.id());
                    result.add(feature);
                    progress = true;
                }
            }
            if (!progress) {
                throw new IllegalArgumentException("Cyclic standalone feature dependencies");
            }
        }
        return List.copyOf(result);
    }

    public static final class Builder {
        private final MeteorIdentity identity;
        private final Path root;
        private final List<StandaloneFeature> features = new ArrayList<>();
        private StandaloneSettings settings;
        private MeteorLogger logger;
        private MeteorVersion frameworkVersion = FRAMEWORK_VERSION;

        private Builder(MeteorIdentity identity, Path root) {
            this.identity = Objects.requireNonNull(identity);
            this.root = Objects.requireNonNull(root);
        }

        public Builder feature(StandaloneFeature value) {
            features.add(Objects.requireNonNull(value));
            return this;
        }

        /** Explicit settings bypass meteor.yml bootstrap, useful for tests or embedded hosts. */
        public Builder settings(StandaloneSettings value) {
            settings = Objects.requireNonNull(value);
            return this;
        }

        public Builder logger(MeteorLogger value) {
            logger = Objects.requireNonNull(value);
            return this;
        }

        public Builder frameworkVersion(MeteorVersion value) {
            frameworkVersion = Objects.requireNonNull(value);
            return this;
        }

        public StandaloneHost build() {
            return new StandaloneHost(this);
        }
    }
}
