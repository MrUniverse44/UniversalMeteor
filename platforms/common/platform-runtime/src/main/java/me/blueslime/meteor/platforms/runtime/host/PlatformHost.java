package me.blueslime.meteor.platforms.runtime.host;

import me.blueslime.meteor.core.api.*;
import me.blueslime.meteor.core.concurrency.TaskExecutor;
import me.blueslime.meteor.core.events.EventBus;
import me.blueslime.meteor.core.logging.MeteorLogger;
import me.blueslime.meteor.core.time.TimerScheduler;
import me.blueslime.meteor.platforms.api.*;
import me.blueslime.meteor.platforms.api.scheduler.PlatformScheduler;
import me.blueslime.meteor.platforms.events.PlatformHostEvent;
import me.blueslime.meteor.platforms.runtime.PlatformRuntime;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BooleanSupplier;

/** Shared native composition. SDK-specific control affinity is supplied by the adapter. */
public final class PlatformHost implements AutoCloseable, Platform {
    @FunctionalInterface
    public interface SchedulerFactory {
        PlatformScheduler create(TaskExecutor io);
    }

    private final PlatformDescriptor descriptor;
    private final HostOptions options;
    private final Path root;
    private final MeteorVersion version;
    private final MeteorLogger logger;
    private final SchedulerFactory factory;
    private final BooleanSupplier control;
    private final PlatformCapabilities capabilities;
    private final List<HostFeature> plan;
    private final EventBus events;
    private final ReentrantLock operation = new ReentrantLock();
    private final List<Active> sessions = new ArrayList<>();
    private volatile PlatformState state = PlatformState.NEW;
    private volatile HostContext context;
    private TaskExecutor io, cpu;
    private TimerScheduler timers;
    private PlatformScheduler scheduler;
    private PlatformRuntime runtime;
    private boolean startupFailed, terminalFailure, closed;

    private static final class Active {
        final HostFeature feature;
        final HostFeature.Session session;
        boolean quiesced, released;

        Active(HostFeature f, HostFeature.Session s) {
            feature = f;
            session = s;
        }
    }

    private PlatformHost(Builder b) {
        descriptor = b.descriptor;
        root = b.root;
        options = b.options;
        version = b.version;
        logger = b.logger;
        factory = b.factory;
        control = b.control;
        capabilities = b.capabilities;
        plan = order(b.features);
        events = new EventBus(f -> logger.error("Platform event callback failed", f.cause()));
    }

    public static Builder builder(
        PlatformDescriptor descriptor,
        Path root,
        MeteorLogger logger,
        SchedulerFactory factory
    ) {
        return new Builder(descriptor, root, logger, factory);
    }

    @Override
    public PlatformDescriptor descriptor() {
        return descriptor;
    }

    @Override
    public PlatformCapabilities capabilities() {
        return capabilities;
    }

    @Override
    public PlatformScheduler scheduler() {
        return context().scheduler();
    }

    public EventBus events() {
        return events;
    }

    public PlatformState state() {
        return state;
    }

    public HostContext context() {
        if (state != PlatformState.RUNNING) {
            throw new IllegalStateException("Host not running: " + state);
        }
        return context;
    }

    private void enter() {
        if (!control.getAsBoolean()) {
            throw new IllegalStateException("Wrong native lifecycle caller");
        }
        if (operation.isHeldByCurrentThread() || !operation.tryLock()) {
            throw new IllegalStateException("Concurrent/reentrant host lifecycle");
        }
    }

    private void transition(PlatformState next) {
        var prior = state;
        state = next;
        if (prior != next && !events.isClosed()) {
            events.publish(new PlatformHostEvent(descriptor, prior, next, Instant.now()));
        }
    }

    public PlatformHost start() {
        enter();
        try {
            if (state == PlatformState.RUNNING) {
                return this;
            }
            if (state != PlatformState.NEW) {
                throw new IllegalStateException("Host cannot restart: " + state);
            }
            transition(PlatformState.STARTING);
            try {
                var directory = Files.createDirectories(root.toAbsolutePath()).toRealPath();
                io = TaskExecutor.io(descriptor.identity().id() + "-io", options.io());
                cpu = TaskExecutor.cpu(descriptor.identity().id() + "-cpu", options.cpu());
                timers = new TimerScheduler(
                    descriptor.identity().id() + "-timer",
                    io,
                    options.timers()
                );
                scheduler = Objects.requireNonNull(factory.create(io));
                runtime = PlatformRuntime.builder(descriptor, scheduler)
                    .capabilities(capabilities)
                    .borrowEvents(events)
                    .build();
                runtime.start();
                context = new HostContext(
                    runtime,
                    runtime.services(),
                    scheduler,
                    events,
                    io,
                    cpu,
                    timers,
                    logger,
                    directory,
                    version,
                    options
                );
                var services = context.services();
                services.register(Platform.class, runtime);
                services.register(PlatformDescriptor.class, descriptor);
                services.register(PlatformScheduler.class, scheduler);
                services.register(MeteorLogger.class, logger);
                for (var feature : plan) {
                    var session = Objects.requireNonNull(feature.factory().create(context));
                    sessions.add(new Active(feature, session));
                    session.start();
                }
                transition(PlatformState.RUNNING);
                return this;
            } catch (Throwable ex) {
                startupFailed = true;
                try {
                    stopInternal();
                } catch (RuntimeException cleanup) {
                    ex.addSuppressed(cleanup);
                }
                if (ex instanceof Error error) {
                    throw error;
                }
                throw new IllegalStateException("Native platform bootstrap failed", ex);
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
            for (var active : sessions.reversed()) {
                if (!active.quiesced) {
                    active.session.quiesce();
                    active.quiesced = true;
                }
            }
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
            if (scheduler != null && !scheduler.awaitIdle(options.drainTimeout())) {
                throw new IllegalStateException("Native scheduler work still active");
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
            for (var active : sessions.reversed()) {
                if (!active.released) {
                    active.session.close();
                    active.released = true;
                }
            }
            if (runtime != null) {
                try {
                    runtime.close();
                } catch (RuntimeException ex) {
                    if (runtime.state() == PlatformState.FAILED) {
                        terminalFailure = true;
                    }
                    throw ex;
                }
            } else if (scheduler != null) {
                scheduler.close();
            }
            transition(
                startupFailed || terminalFailure
                    ? PlatformState.FAILED
                    : PlatformState.STOPPED
            );
            events.close();
            sessions.clear();
            context = null;
            closed = true;
        } catch (Throwable ex) {
            if (ex instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            transition(PlatformState.BLOCKED);
            if (ex instanceof Error error) {
                throw error;
            }
            throw new IllegalStateException(
                "Native host retirement blocked; retry on its control caller",
                ex
            );
        }
    }

    private static List<HostFeature> order(List<HostFeature> values) {
        if (values.size() > 256) {
            throw new IllegalArgumentException("Feature limit");
        }
        var map = new TreeMap<NamespacedKey, HostFeature>();
        for (var f : values) {
            if (map.putIfAbsent(f.id(), f) != null) {
                throw new IllegalArgumentException("Duplicate feature " + f.id());
            }
        }
        for (var f : values) {
            if (!map.keySet().containsAll(f.dependencies())) {
                throw new IllegalArgumentException("Missing dependency for " + f.id());
            }
        }
        var done = new HashSet<NamespacedKey>();
        var result = new ArrayList<HostFeature>();
        while (result.size() < map.size()) {
            boolean progress = false;
            for (var f : map.values()) {
                if (!done.contains(f.id()) && done.containsAll(f.dependencies())) {
                    result.add(f);
                    done.add(f.id());
                    progress = true;
                }
            }
            if (!progress) {
                throw new IllegalArgumentException("Cyclic feature dependencies");
            }
        }
        return List.copyOf(result);
    }

    public static final class Builder {
        private final PlatformDescriptor descriptor;
        private final Path root;
        private final MeteorLogger logger;
        private SchedulerFactory factory;
        private HostOptions options = HostOptions.defaults();
        private MeteorVersion version = MeteorVersion.parse("4.0.0");
        private BooleanSupplier control = () -> true;
        private PlatformCapabilities capabilities = PlatformCapabilities.empty();
        private final List<HostFeature> features = new ArrayList<>();

        private Builder(PlatformDescriptor d, Path r, MeteorLogger l, SchedulerFactory f) {
            descriptor = Objects.requireNonNull(d);
            root = Objects.requireNonNull(r);
            logger = Objects.requireNonNull(l);
            factory = Objects.requireNonNull(f);
        }

        public Builder options(HostOptions o) {
            options = Objects.requireNonNull(o);
            return this;
        }

        public Builder scheduler(SchedulerFactory f) {
            factory = Objects.requireNonNull(f);
            return this;
        }

        public Builder frameworkVersion(MeteorVersion v) {
            version = Objects.requireNonNull(v);
            return this;
        }

        public Builder controlCaller(BooleanSupplier c) {
            control = Objects.requireNonNull(c);
            return this;
        }

        public Builder capabilities(PlatformCapabilities c) {
            capabilities = Objects.requireNonNull(c);
            return this;
        }

        public Builder feature(HostFeature f) {
            features.add(Objects.requireNonNull(f));
            return this;
        }

        public PlatformHost build() {
            return new PlatformHost(this);
        }
    }
}
