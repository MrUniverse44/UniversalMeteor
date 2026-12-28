package me.blueslime.meteor.container.runtime;

import me.blueslime.meteor.container.api.*;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.locks.ReentrantLock;

/**
 * A scoped registry. Fetches read one immutable generation (no registry lock or reflection).
 * Mutations publish a structurally shared table and are serialized. User factories run outside the
 * writer lock. Per-key reservations prevent duplicate construction and detect cycles among
 * registry-managed waits.
 */
public final class ServiceContainer implements ServiceRegistry {
    private record State(
        boolean closed,
        BindingTable bindings
    ) {}

    private final ReentrantLock mutations = new ReentrantLock();
    private volatile State state = new State(false, BindingTable.EMPTY);

    /** All reservation and wait-graph changes are guarded by mutations. */
    private record Creation(
        Thread owner,
        RegistrationOptions options,
        CompletableFuture<Object> result
    ) {}

    private final Map<ServiceKey<?>, Creation> creating = new HashMap<>();

    private record Wait(
        ServiceKey<?> key,
        Creation creation
    ) {}

    private final Map<Thread, Wait> waiting = new IdentityHashMap<>();

    private State open() {
        State current = state;
        if (current.closed()) {
            throw new IllegalStateException("Service container is closed");
        }
        return current;
    }

    @Override
    public <T> Optional<T> find(ServiceKey<T> key) {
        Objects.requireNonNull(key, "key");
        return Optional.ofNullable(value(key, open().bindings().get(key)));
    }

    @Override
    public <T> T fetch(Class<T> type) {
        ServiceKey<T> key = ServiceKey.of(type);
        return value(key, open().bindings().get(key));
    }

    @Override
    public <T> T fetch(Class<T> type, String identifier) {
        ServiceKey<T> key = ServiceKey.of(type, identifier);
        return value(key, open().bindings().get(key));
    }

    private static <T> T value(ServiceKey<T> key, ServiceBinding<?> binding) {
        return binding == null ? null : key.cast(binding.value());
    }

    private void publish(BindingTable.Editor editor) {
        var next = editor.finish();
        if (next != state.bindings()) {
            state = new State(false, next);
        }
    }

    @Override
    public <T> RegistrationHandle<T> register(
        ServiceKey<T> key,
        T instance,
        RegistrationOptions options
    ) {
        ServiceBinding<T> binding = new ServiceBinding<>(key, instance, options);
        mutations.lock();
        try {
            State previous = open();
            if (previous.bindings().get(key) != null) {
                throw new IllegalStateException("Service already registered: " + key);
            }
            ensureNotReservedByOther(key);
            var copy = previous.bindings().edit();
            copy.put(binding);
            publish(copy);
            return new RegistrationHandle<>() {
                @Override
                public ServiceKey<T> key() {
                    return key;
                }

                @Override
                public T value() {
                    return instance;
                }

                @Override
                public void close() {
                    removeIfSame(binding);
                }
            };
        } finally {
            mutations.unlock();
        }
    }

    private void removeIfSame(ServiceBinding<?> expected) {
        mutations.lock();
        try {
            State previous = state;
            if (previous.closed() || previous.bindings().get(expected.key()) != expected) {
                return;
            }
            var copy = previous.bindings().edit();
            copy.remove(expected.key(), expected);
            publish(copy);
        } finally {
            mutations.unlock();
        }
    }

    @Override
    public <T> Optional<T> replace(ServiceKey<T> key, T instance, RegistrationOptions options) {
        var binding = new ServiceBinding<>(key, instance, options);
        mutations.lock();
        try {
            var current = open().bindings();
            ensureNotReservedByOther(key);
            var previous = current.get(key);
            var copy = current.edit();
            copy.put(binding);
            publish(copy);
            return Optional.ofNullable(value(key, previous));
        } finally {
            mutations.unlock();
        }
    }

    /**
     * Strict atomic registration for scoped exports. Existing keys are never overwritten. Closing
     * the batch removes exactly its original bindings in one publication.
     */
    public RegistrationBatch registerAll(Collection<? extends ServiceBinding<?>> bindings) {
        var incoming = validatedBindings(bindings);
        mutations.lock();
        try {
            var previous = open();
            for (var key : incoming.keySet()) {
                if (previous.bindings().get(key) != null) {
                    throw new IllegalStateException("Service already registered: " + key);
                }
                ensureNotReservedByOther(key);
            }
            if (!incoming.isEmpty()) {
                var copy = previous.bindings().edit();
                incoming.values().forEach(copy::put);
                publish(copy);
            }
            return new Batch(this, Map.copyOf(incoming));
        } finally {
            mutations.unlock();
        }
    }

    private static final class Batch implements RegistrationBatch {
        private ServiceContainer container;
        private Map<ServiceKey<?>, ServiceBinding<?>> bindings;

        Batch(ServiceContainer container, Map<ServiceKey<?>, ServiceBinding<?>> bindings) {
            this.container = container;
            this.bindings = bindings;
        }

        @Override
        public synchronized void close() {
            if (container == null) {
                return;
            }
            container.removeBatch(bindings);
            container = null;
            bindings = Map.of();
        }
    }

    private void removeBatch(Map<ServiceKey<?>, ServiceBinding<?>> bindings) {
        mutations.lock();
        try {
            var previous = state;
            if (previous.closed() || bindings.isEmpty()) {
                return;
            }
            var copy = previous.bindings().edit();
            bindings.forEach(copy::remove);
            publish(copy);
        } finally {
            mutations.unlock();
        }
    }

    private static Map<ServiceKey<?>, ServiceBinding<?>> validatedBindings(
        Collection<? extends ServiceBinding<?>> bindings
    ) {
        Objects.requireNonNull(bindings, "bindings");
        Map<ServiceKey<?>, ServiceBinding<?>> incoming = new HashMap<>();
        for (var binding : bindings) {
            Objects.requireNonNull(binding, "binding");
            // Publication identity is fresh even when callers reuse a ServiceBinding record
            // obtained from a previous batch or an earlier snapshot.
            if (incoming.putIfAbsent(binding.key(), freshBinding(binding)) != null) {
                throw new IllegalArgumentException("Duplicate exported binding: " + binding.key());
            }
        }
        return incoming;
    }

    private static <T> ServiceBinding<T> freshBinding(ServiceBinding<T> binding) {
        return new ServiceBinding<>(binding.key(), binding.value(), binding.options());
    }

    /** Validate a batch in full and publish all its bindings in one generation. */
    public void replaceAll(Collection<? extends ServiceBinding<?>> bindings) {
        var incoming = validatedBindings(bindings);
        mutations.lock();
        try {
            var previous = open();
            if (incoming.isEmpty()) {
                return;
            }
            incoming.keySet().forEach(this::ensureNotReservedByOther);
            var copy = previous.bindings().edit();
            incoming.values().forEach(copy::put);
            publish(copy);
        } finally {
            mutations.unlock();
        }
    }

    @Override
    public <T> Optional<T> unregister(ServiceKey<T> key) {
        Objects.requireNonNull(key, "key");
        mutations.lock();
        try {
            var previous = open();
            var existing = previous.bindings().get(key);
            cancelCreation(key);
            if (existing == null) {
                return Optional.empty();
            }
            var copy = previous.bindings().edit();
            copy.remove(key, existing);
            publish(copy);
            return Optional.of(value(key, existing));
        } finally {
            mutations.unlock();
        }
    }

    @Override
    public int unregisterOwner(Object owner) {
        Objects.requireNonNull(owner, "owner");
        mutations.lock();
        try {
            var previous = open();
            var copy = previous.bindings().edit();
            int count = copy.removeMatching(
                b -> b.options().owner() == owner && !b.options().persistent()
            );
            var iterator = creating.entrySet().iterator();
            while (iterator.hasNext()) {
                var entry = iterator.next();
                var creation = entry.getValue();
                if (creation.options().owner() == owner && !creation.options().persistent()) {
                    iterator.remove();
                    creation.result()
                        .completeExceptionally(
                            new ServiceResolutionException(
                                "Service owner retired while constructing "
                                    + entry.getKey()
                            )
                        );
                }
            }
            publish(copy);
            return count;
        } finally {
            mutations.unlock();
        }
    }

    @Override
    public Map<ServiceKey<?>, ServiceBinding<?>> snapshot() {
        return open().bindings().snapshot();
    }

    @Override
    public <T> T getOrCreate(
        ServiceKey<T> key,
        ServiceFactory<? extends T> factory,
        RegistrationOptions options
    ) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(factory, "factory");
        Objects.requireNonNull(options, "options");
        T found = value(key, open().bindings().get(key));
        if (found != null) {
            return found;
        }
        Creation creation;
        boolean construct;
        Thread thread = Thread.currentThread();
        mutations.lock();
        try {
            found = value(key, open().bindings().get(key));
            if (found != null) {
                return found;
            }
            creation = creating.get(key);
            construct = creation == null;
            if (construct) {
                creation = new Creation(thread, options, new CompletableFuture<>());
                creating.put(key, creation);
            } else {
                detectCycle(thread, key, creation);
                waiting.put(thread, new Wait(key, creation));
            }
        } finally {
            mutations.unlock();
        }

        if (!construct) {
            return await(key, creation, thread);
        }

        try {
            T created = key.cast(factory.create(this));
            mutations.lock();
            try {
                var current = open();
                if (creating.get(key) != creation) {
                    throw new ServiceResolutionException(
                        "Service construction was retired: " + key
                    );
                }
                T published = value(key, current.bindings().get(key));
                if (published != null && published != created) {
                    throw new ServiceResolutionException(
                        "Factory registered a different instance for " + key
                    );
                }
                if (published == null) {
                    var editor = current.bindings().edit();
                    editor.put(new ServiceBinding<>(key, created, options));
                    publish(editor);
                }
                creating.remove(key);
                creation.result().complete(created);
                return created;
            } finally {
                mutations.unlock();
            }
        } catch (RuntimeException | Error failure) {
            mutations.lock();
            try {
                creating.remove(key, creation);
                creation.result().completeExceptionally(failure);
            } finally {
                mutations.unlock();
            }
            throw failure;
        }
    }

    private void detectCycle(Thread thread, ServiceKey<?> key, Creation creation) {
        var chain = new ArrayList<ServiceKey<?>>();
        chain.add(key);
        var cursor = creation;
        while (cursor != null) {
            if (cursor.owner() == thread) {
                throw new ServiceResolutionException("Circular service construction: " + chain);
            }
            var next = waiting.get(cursor.owner());
            if (next == null
                || next.creation().result().isDone()
                || creating.get(next.key()) != next.creation()) {
                break;
            }
            chain.add(next.key());
            cursor = next.creation();
        }
    }

    private <T> T await(ServiceKey<T> key, Creation creation, Thread thread) {
        try {
            return key.cast(creation.result().get());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new ServiceResolutionException("Interrupted while resolving " + key, interrupted);
        } catch (ExecutionException failed) {
            var cause = failed.getCause();
            if (cause instanceof RuntimeException runtime) {
                throw runtime;
            }
            if (cause instanceof Error error) {
                throw error;
            }
            throw new ServiceResolutionException("Service construction failed: " + key, cause);
        } finally {
            mutations.lock();
            try {
                waiting.remove(thread);
            } finally {
                mutations.unlock();
            }
        }
    }

    private void ensureNotReservedByOther(ServiceKey<?> key) {
        var creation = creating.get(key);
        if (creation != null && creation.owner() != Thread.currentThread()) {
            throw new IllegalStateException("Service construction already in progress: " + key);
        }
    }

    private void cancelCreation(ServiceKey<?> key) {
        var creation = creating.remove(key);
        if (creation != null) {
            creation.result()
                .completeExceptionally(
                    new ServiceResolutionException(
                        "Service unregistered while being constructed: " + key
                    )
                );
        }
    }

    /** Creates a fresh object with strict injection against already registered dependencies. */
    public <T> T create(Class<T> type) {
        open();
        T instance = InjectionEngine.construct(type, this);
        InjectionEngine.inject(instance, this);
        replaceAll(InjectionEngine.exports(instance, RegistrationOptions.ownedBy(instance)));
        return instance;
    }

    /**
     * No implicit destruction of external service instances. Lifecycle orchestration is separate.
     */
    @Override
    public void close() {
        mutations.lock();
        try {
            state = new State(true, BindingTable.EMPTY);
            creating.forEach(
                (key, creation) -> creation.result()
                    .completeExceptionally(
                        new IllegalStateException(
                            "Service container closed during construction: "
                                + key
                        )
                    )
            );
            creating.clear();
        } finally {
            mutations.unlock();
        }
    }
}
