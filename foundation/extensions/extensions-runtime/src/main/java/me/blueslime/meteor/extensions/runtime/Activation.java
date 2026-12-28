package me.blueslime.meteor.extensions.runtime;

import me.blueslime.meteor.core.api.*;
import me.blueslime.meteor.core.concurrency.*;
import me.blueslime.meteor.core.events.*;
import me.blueslime.meteor.core.events.EventListener;
import me.blueslime.meteor.core.lifecycle.*;
import me.blueslime.meteor.core.time.*;
import me.blueslime.meteor.container.api.ServiceResolver;
import me.blueslime.meteor.container.api.ServiceKey;
import me.blueslime.meteor.container.api.RegistrationOptions;
import me.blueslime.meteor.container.runtime.InjectionEngine;
import me.blueslime.meteor.container.runtime.ServiceContainer;
import me.blueslime.meteor.extensions.api.*;
import me.blueslime.meteor.extensions.loader.EntrypointLease;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.Callable;

/**
 * One entrypoint in one generation. Lifecycle context and resources never escape the owned scope.
 */
final class Activation implements ExtensionSession {
    final ExtensionDescriptor descriptor;
    final ActivationId id;
    final ActivationGate gate = new ActivationGate();
    final Path data;
    final TaskScope tasks;
    final TimerScope timers;
    final ServiceContainer services = new ServiceContainer();
    private final List<Subscription> subscriptions = new ArrayList<>();
    private final Set<QuiescentScope> externalScopes = Collections.newSetFromMap(new IdentityHashMap<>());
    private RuntimeException scopeSealFailure;
    private final List<OwnedWork> timerHandles = new ArrayList<>();
    private final EventBus bus;
    private final ServiceResolver host;
    private final ClassLoader parent;
    private List<Activation> dependencies = List.of();
    private EntrypointLease lease;
    private ClassLoader loader;
    private Extension extension;
    private LifecycleCoordinator lifecycle;
    volatile ExtensionState state = ExtensionState.LOADED;
    boolean unsafeCleanup;
    private boolean lifecycleEntered;

    Activation(
        ExtensionDescriptor descriptor,
        Path data,
        EntrypointLease lease,
        ClassLoader loader,
        ClassLoader parent,
        TaskExecutor worker,
        TimerScheduler timer,
        EventBus bus,
        ServiceResolver host
    ) {
        this.descriptor = descriptor;
        this.id = ActivationId.create(descriptor.id());
        this.data = data;
        this.lease = lease;
        this.loader = loader;
        this.parent = parent;
        this.bus = bus;
        this.host = host;
        var owner = descriptor.id().child(id.generation().toString());
        tasks = worker.openScope(owner);
        try {
            timers = timer.openScope(owner);
        } catch (RuntimeException ex) {
            tasks.shutdown();
            throw ex;
        }
    }

    void dependencies(List<Activation> values) {
        dependencies = List.copyOf(values);
    }

    void start(RuntimeOptions options) throws Exception {
        state = ExtensionState.STARTING;
        // Constructors must not create unmanaged resources. No lifecycle context exists yet.
        extension = lease.instantiate();
        lifecycle = LifecycleCoordinator.builder(descriptor.identity())
            .add(
                LifecycleComponent.of(
                    descriptor.id(),
                    new Lifecycle() {
                        @Override
                        public void start(LifecycleContext context)
                            throws Exception {
                            extension.start(new Context(context));
                        }

                        @Override
                        public void stop(LifecycleContext context)
                            throws Exception {
                            extension.stop(new Context(context));
                        }
                    }
                )
                    .withTimeouts(options.hooks())
            )
            .build();
        lifecycleEntered = true;
        try {
            hook(
                () -> {
                    lifecycle.start();
                    return null;
                }
            );
        } catch (Throwable failure) {
            // Startup admission was closed. Lifecycle has already rolled back.
            unsafeCleanup = lifecycle.snapshot().failures().stream()
                .anyMatch(f -> f.phase() != LifecyclePhase.START);
            throw failure;
        }
    }

    void activate(RuntimeOptions options) throws Exception {
        gate.open();
        state = ExtensionState.ACTIVE;
        // Track admission before the hook, so jobs created here are drained if the hook fails.
        var deadline = Deadline.after(options.hooks().start());
        hook(
            () -> {
                extension.activated(this);
                return null;
            }
        );
        if (Thread.currentThread().isInterrupted()) {
            throw new InterruptedException("Activation interrupted: " + id);
        }
        if (deadline.isExpired()) {
            throw new IllegalStateException("Activation hook exceeded start budget: " + id);
        }
    }

    private <T> T hook(Callable<T> work) throws Exception {
        return gate.hook(() -> lease.withContext(work));
    }

    void seal() {
        List<QuiescentScope> scopes;
        synchronized (gate) {
            gate.seal();
            subscriptions.forEach(Subscription::close);
            subscriptions.clear();
            scopes = List.copyOf(externalScopes);
        }
        tasks.shutdown();
        timers.shutdown();
        scopeSealFailure = null;
        for (var scope : scopes) {
            try {
                scope.shutdown();
            } catch (RuntimeException ex) {
                if (scopeSealFailure == null) {
                    scopeSealFailure = ex;
                } else if (scopeSealFailure != ex) {
                    scopeSealFailure.addSuppressed(ex);
                }
            }
        }
        state = ExtensionState.STOPPING;
    }

    boolean drain(Deadline deadline) throws InterruptedException {
        if (scopeSealFailure != null) {
            throw new IllegalStateException("External scope failed to seal", scopeSealFailure);
        }
        if (!tasks.awaitIdle(deadline.remaining())
            || !timers.awaitTermination(deadline.remaining())) {
            return false;
        }
        for (var scope : externalScopes) {
            if (!scope.awaitIdle(deadline.remaining())) {
                return false;
            }
        }
        return gate.awaitIdle(deadline);
    }

    void retire() throws Exception {
        if (state == ExtensionState.INACTIVE) {
            return;
        }
        if (unsafeCleanup) {
            throw new IllegalStateException(
                "Unproven lifecycle/resource cleanup; process restart may be required"
            );
        }
        // Adapters have drained. Close their infrastructure before extension resources.
        for (var scope : List.copyOf(externalScopes)) {
            scope.close();
            synchronized (gate) {
                externalScopes.remove(scope);
            }
        }
        if (lifecycleEntered && !lifecycle.state().isTerminal()) {
            try {
                hook(
                    () -> {
                        lifecycle.stop();
                        return null;
                    }
                );
            } catch (Throwable failure) {
                unsafeCleanup = true;
                throw failure;
            }
        }
        // Every timer has physically retired. Detach externally retained managed handles.
        timerHandles.forEach(OwnedWork::snapshot);
        timerHandles.clear();
        services.close();
        lease.close();
        // No manager cache retains the old instance, context, exception or classloader.
        extension = null;
        lifecycle = null;
        lease = null;
        loader = null;
        dependencies = List.of();
        state = ExtensionState.INACTIVE;
    }

    @Override
    public ActivationId activation() {
        return id;
    }

    @Override
    public <T> Optional<T> find(Class<T> type) {
        return find(ServiceKey.of(type));
    }

    @Override
    public <T> Optional<T> find(ServiceKey<T> key) {
        gate.requireCallback();
        Objects.requireNonNull(key);
        Class<T> type = key.type();
        var local = services.find(key);
        if (local.isPresent()) {
            return local;
        }
        T found = null;
        for (var provider : dependencies) {
            if (provider.state == ExtensionState.INACTIVE) {
                continue;
            }
            // An exported API defined by that provider, a same-JAR private type, or a canonical
            // shared type.
            if (type.getClassLoader() == provider.loader) {
                if (loader != provider.loader
                    && provider.descriptor.exports().stream()
                        .noneMatch(p -> ExtensionNames.covers(p, type.getPackageName()))) {
                    continue;
                }
            } else if (!type.isPrimitive()) {
                try {
                    if (Class.forName(type.getName(), false, parent) != type) {
                        continue;
                    }
                } catch (ClassNotFoundException ex) {
                    continue;
                }
            }
            var instance = provider.services.find(key);
            if (instance.isPresent()) {
                if (found != null) {
                    throw new IllegalStateException(
                        "Ambiguous declared dependency service: " + key
                    );
                }
                found = instance.get();
            }
        }
        return found == null ? host.find(key) : Optional.of(found);
    }

    @Override
    public <E extends Event> Subscription subscribe(
        Class<E> type,
        EventPriority priority,
        boolean receiveCancelled,
        EventListener<? super E> listener
    ) {
        gate.requireCallback();
        Objects.requireNonNull(listener);
        synchronized (gate) {
            gate.requireRegistration();
            // Exact handles. A dispatch already claimed after seal cannot enter user code.
            var sub = new OwnedSubscription(
                bus.subscribe(
                    type,
                    new SubscriptionOptions(
                        tasks.owner(),
                        priority,
                        receiveCancelled
                    ),
                    event -> gate.invoke(
                        () -> lease.withContext(
                            () -> {
                                listener.onEvent(event);
                                return null;
                            }
                        ),
                        null
                    )
                )
            );
            subscriptions.removeIf(s -> !s.isActive());
            subscriptions.add(sub);
            return sub;
        }
    }

    @Override
    public ManagedWork execute(TaskBody<Void> body) {
        gate.requireCallback();
        Objects.requireNonNull(body);
        synchronized (gate) {
            gate.requireActive();
            var handle = tasks.submit(
                token -> gate.invoke(
                    () -> lease.withContext(() -> body.run(token)),
                    null
                )
            );
            return OwnedWork.task(handle);
        }
    }

    @Override
    public ManagedWork schedule(Duration delay, TaskBody<Void> body) {
        gate.requireCallback();
        Objects.requireNonNull(body);
        synchronized (gate) {
            gate.requireActive();
            var handle = timers.schedule(
                delay,
                token -> gate.invoke(
                    () -> lease.withContext(() -> body.run(token)),
                    null
                )
            );
            return trackTimer(handle);
        }
    }

    @Override
    public ManagedWork repeat(
        Duration delay,
        Duration interval,
        RepeatMode mode,
        TaskBody<Void> body
    ) {
        gate.requireCallback();
        Objects.requireNonNull(body);
        synchronized (gate) {
            gate.requireActive();
            var handle = timers.repeat(
                delay,
                interval,
                mode,
                token -> gate.invoke(
                    () -> lease.withContext(() -> body.run(token)),
                    null
                )
            );
            return trackTimer(handle);
        }
    }

    // Called under the gate, not from the scheduler thread. Periodically compact finished handles.
    private ManagedWork trackTimer(TimerHandle handle) {
        if (timerHandles.size() >= 64) {
            timerHandles.removeIf(w -> w.snapshot().terminal());
        }
        var owned = OwnedWork.timer(handle);
        timerHandles.add(owned);
        return owned;
    }

    @Override
    public <S extends QuiescentScope> S adoptScope(S scope) {
        gate.requireCallback();
        Objects.requireNonNull(scope);
        synchronized (gate) {
            gate.requireActive();
            if (!externalScopes.add(scope)) {
                throw new IllegalArgumentException("Scope already owned");
            }
        }
        return scope;
    }

    private record ManagedValue<T>(
        T value
    ) {}

    @Override
    public <T> T invokeManaged(Callable<T> callback) throws Exception {
        Objects.requireNonNull(callback);
        var accepted = gate.invoke(() -> new ManagedValue<>(lease.withContext(callback)), null);
        if (accepted == null) {
            throw new java.util.concurrent.CancellationException("Extension activation is sealed");
        }
        return accepted.value();
    }

    @Override
    public void publish(Event event) {
        gate.requireCallback();
        gate.requireActive();
        bus.publish(event);
    }

    ArtifactSnapshot.ActivationSnapshot snapshot() {
        int extensionTasks = tasks.outstanding();
        synchronized (gate) {
            for (var scope : externalScopes) {
                extensionTasks += scope.outstanding();
            }
        }
        return new ArtifactSnapshot.ActivationSnapshot(
            id,
            state,
            extensionTasks,
            timers.outstanding(),
            gate.callbacks()
        );
    }

    private final class Context implements ExtensionContext {
        private final LifecycleContext context;

        Context(LifecycleContext context) {
            this.context = context;
        }

        @Override
        public ActivationId activation() {
            return id;
        }

        @Override
        public ExtensionDescriptor descriptor() {
            return descriptor;
        }

        @Override
        public Path dataDirectory() {
            return data;
        }

        @Override
        public LifecycleContext lifecycle() {
            return context;
        }

        @Override
        public <T> Optional<T> find(Class<T> type) {
            return Activation.this.find(type);
        }

        @Override
        public <T> Optional<T> find(ServiceKey<T> key) {
            return Activation.this.find(key);
        }

        @Override
        public ExtensionSession session() {
            return Activation.this;
        }

        @Override
        public <T> T provide(Class<T> type, T value) {
            return provide(ServiceKey.of(type), value);
        }

        @Override
        public <T> T provide(ServiceKey<T> key, T value) {
            requireStart();
            var registration = services.register(key, value, RegistrationOptions.ownedBy(Activation.this));
            try {
                context.own("service " + key, registration);
            } catch (RuntimeException ex) {
                registration.close();
                throw ex;
            }
            return value;
        }

        @Override
        public <T> T create(Class<T> type) {
            requireStart();
            T instance = InjectionEngine.construct(type, Activation.this);
            InjectionEngine.inject(instance, Activation.this);
            var exports = InjectionEngine.exports(instance, RegistrationOptions.ownedBy(Activation.this));
            // Prepare exports before publication, never implicitly replace a binding.
            var registration = services.registerAll(exports);
            try {
                context.own("service exports " + type.getName(), registration);
            } catch (RuntimeException ex) {
                registration.close();
                throw ex;
            }
            return instance;
        }

        private void requireStart() {
            gate.requireCallback();
            if (context.phase() != LifecyclePhase.START) {
                throw new IllegalStateException("Services may be provided only during start");
            }
            context.remainingTime();
        }
    }
}
