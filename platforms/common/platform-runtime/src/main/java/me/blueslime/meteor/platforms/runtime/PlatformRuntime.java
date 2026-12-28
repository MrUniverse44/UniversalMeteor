package me.blueslime.meteor.platforms.runtime;

import me.blueslime.meteor.container.api.*;
import me.blueslime.meteor.container.runtime.ServiceContainer;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.core.events.EventBus;
import me.blueslime.meteor.core.lifecycle.*;
import me.blueslime.meteor.platforms.api.*;
import me.blueslime.meteor.platforms.api.scheduler.PlatformScheduler;
import me.blueslime.meteor.platforms.events.PlatformLifecycleEvent;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.locks.ReentrantLock;

/**
 * One platform activation. Normal stop drains scheduler work before releasing service resources. A
 * drain failure is BLOCKED, not STOPPED. Retry on a valid host thread. The lifecycle coordinator
 * owns hook ordering and rollback, not the adapter's native host.
 */
public final class PlatformRuntime implements PlatformServices, AutoCloseable {
    private final PlatformDescriptor descriptor;
    private final PlatformCapabilities capabilities;
    private final ServiceContainer services = new ServiceContainer();
    private final EventBus events;
    private final boolean ownsEvents;
    private final PlatformScheduler scheduler;
    private final LifecycleCoordinator lifecycle;
    private final ReentrantLock operation = new ReentrantLock();
    private volatile PlatformState state = PlatformState.NEW;
    private boolean startupFailed, lifecycleCleanupFailed, closed;

    private PlatformRuntime(Builder builder) {
        descriptor = builder.descriptor;
        capabilities = builder.capabilities;
        scheduler = builder.scheduler;
        ownsEvents = builder.borrowedEvents == null;
        events = ownsEvents ? new EventBus() : builder.borrowedEvents;
        var plan = LifecycleCoordinator.builder(descriptor.identity())
            .parallelStartLimit(builder.parallelStartLimit);
        for (var entry : builder.modules) {
            var component = new LifecycleComponent(
                entry.id(),
                new Lifecycle() {
                    @Override
                    public void start(LifecycleContext context) throws Exception {
                        entry.module().start(PlatformRuntime.this, context);
                    }

                    @Override
                    public void stop(LifecycleContext context) throws Exception {
                        entry.module().stop(PlatformRuntime.this, context);
                    }
                },
                entry.dependencies(),
                entry.timeouts()
            );
            plan.add(entry.parallelStart() ? component.withParallelStart() : component);
        }
        lifecycle = plan.build();
    }

    public static Builder builder(PlatformDescriptor descriptor, PlatformScheduler scheduler) {
        return new Builder(descriptor, scheduler);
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
    public ServiceRegistry services() {
        return services;
    }

    @Override
    public EventBus events() {
        return events;
    }

    public PlatformState state() {
        return state;
    }

    public LifecycleSnapshot lifecycleSnapshot() {
        return lifecycle.snapshot();
    }

    /** Scheduler admission is exposed only after all startup hooks succeed. */
    @Override
    public PlatformScheduler scheduler() {
        if (state != PlatformState.RUNNING) {
            throw new IllegalStateException("Platform runtime is not running");
        }
        return scheduler;
    }

    public void start() {
        enter();
        try {
            if (state == PlatformState.RUNNING) {
                return;
            }
            if (state != PlatformState.NEW) {
                throw new IllegalStateException("Platform runtime cannot restart: " + state);
            }
            transition(PlatformState.STARTING);
            try {
                lifecycle.start();
            } catch (RuntimeException ex) {
                startupFailed = true;
                try {
                    stopInternal();
                } catch (RuntimeException cleanup) {
                    ex.addSuppressed(cleanup);
                }
                throw ex;
            }
            transition(PlatformState.RUNNING);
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
            scheduler.close();
        } catch (RuntimeException ex) {
            transition(PlatformState.BLOCKED);
            throw ex;
        }
        RuntimeException failure = null;
        try {
            lifecycle.stop();
        } catch (RuntimeException ex) {
            lifecycleCleanupFailed = true;
            failure = ex;
        }
        try {
            services.close();
        } catch (RuntimeException ex) {
            lifecycleCleanupFailed = true;
            if (failure == null) {
                failure = ex;
            } else if (failure != ex) {
                failure.addSuppressed(ex);
            }
        }
        transition(
            startupFailed || lifecycleCleanupFailed
                ? PlatformState.FAILED
                : PlatformState.STOPPED
        );
        if (ownsEvents) {
            events.close();
        }
        closed = true;
        if (failure != null) {
            throw failure;
        }
    }

    private void enter() {
        if (operation.isHeldByCurrentThread() || !operation.tryLock()) {
            throw new IllegalStateException("Concurrent/reentrant platform lifecycle operation");
        }
    }

    private void transition(PlatformState next) {
        var previous = state;
        state = next;
        if (previous != next && !events.isClosed()) {
            events.publish(new PlatformLifecycleEvent(descriptor, previous, next, Instant.now()));
        }
    }

    private record Entry(
        NamespacedKey id,
        PlatformModule module,
        Set<NamespacedKey> dependencies,
        LifecycleTimeouts timeouts,
        boolean parallelStart
    ) {}

    public static final class Builder {
        private final PlatformDescriptor descriptor;
        private final PlatformScheduler scheduler;
        private final List<Entry> modules = new ArrayList<>();
        private PlatformCapabilities capabilities = PlatformCapabilities.empty();
        private boolean built;
        private int parallelStartLimit = Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors()));
        private EventBus borrowedEvents;

        private Builder(PlatformDescriptor descriptor, PlatformScheduler scheduler) {
            this.descriptor = Objects.requireNonNull(descriptor);
            this.scheduler = Objects.requireNonNull(scheduler);
        }

        /** Borrow a host bus. The host must close it after its outer lifecycle has retired. */
        public Builder borrowEvents(EventBus value) {
            if (Objects.requireNonNull(value).isClosed()) {
                throw new IllegalArgumentException("Event bus closed");
            }
            borrowedEvents = value;
            return this;
        }

        public Builder capabilities(PlatformCapabilities value) {
            capabilities = Objects.requireNonNull(value);
            return this;
        }

        public Builder add(NamespacedKey id, PlatformModule module, NamespacedKey... dependencies) {
            return add(id, module, LifecycleTimeouts.DEFAULT, dependencies);
        }

        public Builder add(
            NamespacedKey id,
            PlatformModule module,
            LifecycleTimeouts timeouts,
            NamespacedKey... dependencies
        ) {
            return addEntry(id, module, timeouts, false, dependencies);
        }

        /**
         * Opt-in for independent I/O initialization that never touches native platform APIs. Stop
         * and cleanup still run on the caller, after all starts finish.
         */
        public Builder addParallel(
            NamespacedKey id,
            PlatformModule module,
            NamespacedKey... dependencies
        ) {
            return addParallel(id, module, LifecycleTimeouts.DEFAULT, dependencies);
        }

        public Builder addParallel(
            NamespacedKey id,
            PlatformModule module,
            LifecycleTimeouts timeouts,
            NamespacedKey... dependencies
        ) {
            return addEntry(id, module, timeouts, true, dependencies);
        }

        public Builder parallelStartLimit(int limit) {
            if (limit < 1 || limit > 64) {
                throw new IllegalArgumentException("Parallel start limit must be in [1, 64]");
            }
            parallelStartLimit = limit;
            return this;
        }

        private Builder addEntry(
            NamespacedKey id,
            PlatformModule module,
            LifecycleTimeouts timeouts,
            boolean parallel,
            NamespacedKey... dependencies
        ) {
            modules.add(
                new Entry(
                    Objects.requireNonNull(id),
                    Objects.requireNonNull(module),
                    Set.of(dependencies),
                    Objects.requireNonNull(timeouts),
                    parallel
                )
            );
            return this;
        }

        /** Ownership of the scheduler transfers only on successful build. */
        public PlatformRuntime build() {
            if (built) {
                throw new IllegalStateException("Builder already transferred scheduler ownership");
            }
            var runtime = new PlatformRuntime(this);
            built = true;
            return runtime;
        }
    }
}
