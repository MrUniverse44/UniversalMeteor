package me.blueslime.meteor.core.events;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.core.concurrency.CancellationToken;
import me.blueslime.meteor.core.concurrency.TaskHandle;
import me.blueslime.meteor.core.concurrency.TaskScope;

import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Local, typed domain event bus. Default dispatch is synchronous, on the caller's thread. Registry
 * mutations publish a sorted immutable snapshot. Dispatch does not take the registry lock. A
 * ClassValue caches polymorphic routing per registry generation. Do not use this bus as a
 * replacement for native platform event or scheduler adapters.
 */
public final class EventBus implements AutoCloseable {
    private final ReentrantLock mutation = new ReentrantLock();
    private final EventErrorHandler errors;
    private static final Comparator<Registration<?>> ORDER = Comparator
        .<Registration<?>, EventPriority>comparing(r -> r.options.priority())
        .thenComparingLong(r -> r.id);
    private static final DispatchReport EMPTY_SUCCESS = new DispatchReport(
        0,
        0,
        0,
        0,
        List.of(),
        DispatchReport.StopReason.COMPLETED
    );
    private long sequence;
    private volatile Registry registry = new Registry(false, List.of());

    public EventBus() {
        this(EventErrorHandler.reportOnly());
    }

    public EventBus(EventErrorHandler errors) {
        this.errors = Objects.requireNonNull(errors, "errors");
    }

    public <E extends Event> Subscription subscribe(
        Class<E> type,
        NamespacedKey owner,
        EventListener<? super E> listener
    ) {
        return subscribe(type, SubscriptionOptions.of(owner), listener);
    }

    public <E extends Event> Subscription subscribe(
        Class<E> type,
        SubscriptionOptions options,
        EventListener<? super E> listener
    ) {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(options, "options");
        Objects.requireNonNull(listener, "listener");
        if (!Event.class.isAssignableFrom(type)) {
            throw new IllegalArgumentException("Not a Meteor Event type: " + type);
        }
        mutation.lock();
        try {
            var current = requireOpen();
            var registration = new Registration<>(this, ++sequence, type, options, listener);
            var next = new ArrayList<>(current.registrations);
            int insertion = Collections.binarySearch(next, registration, ORDER);
            next.add(insertion < 0 ? -insertion - 1 : insertion, registration);
            registry = new Registry(false, next);
            return registration;
        } finally {
            mutation.unlock();
        }
    }

    public int subscriptionCount() {
        return registry.registrations.size();
    }

    public boolean isClosed() {
        return registry.closed;
    }

    /** Remove only subscriptions for the given owner. Other owners are unaffected. */
    public int unsubscribeOwner(NamespacedKey owner) {
        Objects.requireNonNull(owner, "owner");
        mutation.lock();
        try {
            var current = registry;
            var next = new ArrayList<Registration<?>>(current.registrations.size());
            int count = 0;
            for (var registration : current.registrations) {
                if (registration.owner().equals(owner)) {
                    registration.deactivate();
                    count++;
                } else {
                    next.add(registration);
                }
            }
            if (count != 0) {
                registry = new Registry(current.closed, next);
            }
            return count;
        } finally {
            mutation.unlock();
        }
    }

    private void unsubscribe(Registration<?> registration) {
        mutation.lock();
        try {
            if (registration.bus != this) {
                return;
            }
            registration.deactivate();
            var current = registry;
            var next = new ArrayList<>(current.registrations);
            next.remove(registration);
            registry = new Registry(current.closed, next);
        } finally {
            mutation.unlock();
        }
    }

    /** Seal and detach listeners. Does not own or close executors or wait for claimed callbacks. */
    @Override
    public void close() {
        mutation.lock();
        try {
            var current = registry;
            if (!current.closed) {
                current.registrations.forEach(Registration::deactivate);
                registry = new Registry(true, List.of());
            }
        } finally {
            mutation.unlock();
        }
    }

    public DispatchReport publish(Event event) {
        return publish(event, DispatchPolicy.CONTINUE_ON_ERROR);
    }

    public DispatchReport publish(Event event, DispatchPolicy policy) {
        Objects.requireNonNull(event, "event");
        Objects.requireNonNull(policy, "policy");
        return dispatch(event, requireOpen().routes.get(event.getClass()), policy, null);
    }

    public TaskHandle<DispatchReport> publishAsync(AsyncEvent event, TaskScope scope) {
        return publishAsync(event, scope, DispatchPolicy.CONTINUE_ON_ERROR);
    }

    /**
     * Capture routing at publication, recheck listener liveness before invocation. All listeners
     * for this individual event run sequentially in one scoped background job. The caller owns the
     * scope and rejection/terminal task outcome.
     */
    public TaskHandle<DispatchReport> publishAsync(
        AsyncEvent event,
        TaskScope scope,
        DispatchPolicy policy
    ) {
        Objects.requireNonNull(event, "event");
        Objects.requireNonNull(scope, "scope");
        Objects.requireNonNull(policy, "policy");
        if (event instanceof CancellableEvent) {
            throw new IllegalArgumentException("Cancellable events must be synchronous");
        }
        var candidates = requireOpen().routes.get(event.getClass());
        return scope.submit(token -> dispatch(event, candidates, policy, token));
    }

    private Registry requireOpen() {
        var current = registry;
        if (current.closed) {
            throw new IllegalStateException("Event bus is closed");
        }
        return current;
    }

    private DispatchReport dispatch(
        Event event,
        Registration<?>[] candidates,
        DispatchPolicy policy,
        CancellationToken token
    ) {
        int invoked = 0, skippedCancelled = 0, skippedInactive = 0;
        ArrayList<EventFailure> failures = null; // normal dispatches allocate no failure buffer
        var stop = DispatchReport.StopReason.COMPLETED;
        for (var registration : candidates) {
            if (token != null) {
                token.throwIfCancellationRequested();
            }
            if (Thread.currentThread().isInterrupted()) {
                stop = DispatchReport.StopReason.INTERRUPTED;
                break;
            }
            try {
                switch (registration.invokeIfActive(event)) {
                case INVOKED -> invoked++;
                case INACTIVE -> skippedInactive++;
                case CANCELLED -> skippedCancelled++;
                }
            } catch (Exception cause) {
                invoked++;
                if (cause instanceof CancellationException cancellation
                    && token != null
                    && token.isCancellationRequested()) {
                    throw cancellation;
                }
                var failure = new EventFailure(
                    registration.id,
                    registration.owner(),
                    event.getClass(),
                    cause,
                    null
                );
                Exception handlerFailure = null;
                try {
                    errors.onError(failure);
                } catch (Exception ex) {
                    handlerFailure = ex;
                }
                if (failures == null) {
                    failures = new ArrayList<>();
                }
                failures.add(
                    new EventFailure(
                        registration.id,
                        registration.owner(),
                        event.getClass(),
                        cause,
                        handlerFailure
                    )
                );
                if (cause instanceof InterruptedException
                    || handlerFailure instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }
                if (Thread.currentThread().isInterrupted()) {
                    stop = DispatchReport.StopReason.INTERRUPTED;
                    break;
                }
                if (policy == DispatchPolicy.FAIL_FAST) {
                    stop = DispatchReport.StopReason.FAIL_FAST;
                    break;
                }
            }
        }
        if (token != null) {
            token.throwIfCancellationRequested();
        }
        if (Thread.currentThread().isInterrupted()) {
            stop = DispatchReport.StopReason.INTERRUPTED;
        }
        if (candidates.length == 0 && stop == DispatchReport.StopReason.COMPLETED) {
            return EMPTY_SUCCESS;
        }
        return new DispatchReport(
            candidates.length,
            invoked,
            skippedCancelled,
            skippedInactive,
            failures == null ? List.of() : failures,
            stop
        );
    }

    private static final class Registry {
        final boolean closed;
        final List<Registration<?>> registrations;
        final ClassValue<Registration<?>[]> routes = new ClassValue<>() {
            @Override
            protected Registration<?>[] computeValue(Class<?> type) {
                return registrations.stream()
                    .filter(r -> r.type.isAssignableFrom(type))
                    .toArray(Registration<?>[]::new);
            }
        };

        Registry(boolean closed, List<Registration<?>> registrations) {
            this.closed = closed;
            this.registrations = List.copyOf(registrations);
        }
    }

    private enum Invocation {
        INVOKED,
        INACTIVE,
        CANCELLED
    }

    private static final class Registration<E extends Event> implements Subscription {
        private volatile EventBus bus;
        private final long id;
        private final Class<E> type;
        private final SubscriptionOptions options;
        private volatile EventListener<? super E> listener;

        Registration(
            EventBus bus,
            long id,
            Class<E> type,
            SubscriptionOptions options,
            EventListener<? super E> listener
        ) {
            this.bus = bus;
            this.id = id;
            this.type = type;
            this.options = options;
            this.listener = listener;
        }

        Invocation invokeIfActive(Event event) throws Exception {
            // Read once: a non-null listener is a claim. Unsubscribe does not join
            // in-flight claims. No per-callback adapter/lambda allocation is needed.
            var current = listener;
            if (current == null) {
                return Invocation.INACTIVE;
            }
            if (event instanceof CancellableEvent cancellable
                && cancellable.isCancelled()
                && !options.receiveCancelled()) {
                return Invocation.CANCELLED;
            }
            current.onEvent(type.cast(event));
            return Invocation.INVOKED;
        }

        void deactivate() {
            listener = null;
            bus = null;
        }

        @Override
        public long id() {
            return id;
        }

        @Override
        public NamespacedKey owner() {
            return options.owner();
        }

        @Override
        public boolean isActive() {
            return listener != null;
        }

        @Override
        public void close() {
            var current = bus;
            if (current != null) {
                current.unsubscribe(this);
            }
        }
    }
}
