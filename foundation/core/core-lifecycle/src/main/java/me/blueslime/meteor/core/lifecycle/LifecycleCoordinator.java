package me.blueslime.meteor.core.lifecycle;

import me.blueslime.meteor.core.api.MeteorIdentity;
import me.blueslime.meteor.core.api.NamespacedKey;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.LongSupplier;

/**
 * Coordinates one activation of an immutable component graph. Not a registry or scheduler.
 *
 * <p>Hooks run on the thread calling start/stop unless a component explicitly opts into bounded
 * parallel startup. A concurrent or reentrant mutation fails fast rather than waiting on a hook.
 * read-only snapshots never acquire the operation lock. On failure, best-effort rollback stops
 * attempted components and closes their owned resources in reverse order. A terminal coordinator is
 * not reusable.
 */
public final class LifecycleCoordinator implements AutoCloseable {
    private record Activation(
        LifecycleComponent component,
        ResourceStack resources
    ) {}

    private final MeteorIdentity identity;
    private List<LifecycleComponent> plan;
    private final List<NamespacedKey> startupOrder;
    private final LongSupplier nanoTime;
    private final int parallelStartLimit;
    private final ReentrantLock operation = new ReentrantLock();
    private final Map<NamespacedKey, LifecycleState> states = new LinkedHashMap<>();
    private final ArrayDeque<Activation> entered = new ArrayDeque<>();
    private final Set<AutoCloseable> owned = Collections
        .synchronizedSet(Collections.newSetFromMap(new IdentityHashMap<>()));
    private final ArrayList<LifecycleFailure> failures = new ArrayList<>();
    private LifecycleState state = LifecycleState.NEW;
    private volatile LifecycleSnapshot snapshot;

    private LifecycleCoordinator(
        MeteorIdentity identity,
        List<LifecycleComponent> plan,
        LongSupplier nanoTime,
        int parallelStartLimit
    ) {
        this.identity = identity;
        this.plan = plan;
        this.startupOrder = plan.stream().map(LifecycleComponent::id).toList();
        this.nanoTime = Objects.requireNonNull(nanoTime, "nanoTime");
        this.parallelStartLimit = parallelStartLimit;
        startupOrder.forEach(id -> states.put(id, LifecycleState.NEW));
        publish();
    }

    public static Builder builder(MeteorIdentity identity) {
        return new Builder(identity);
    }

    /** Immutable deterministic order, validated before any callback is executed. */
    public List<NamespacedKey> startupOrder() {
        return startupOrder;
    }

    public LifecycleSnapshot snapshot() {
        return snapshot;
    }

    public LifecycleState state() {
        return snapshot.state();
    }

    public LifecycleSnapshot start() {
        enterOperation();
        var interrupts = new Interrupts();
        try {
            if (state == LifecycleState.RUNNING) {
                return snapshot;
            }
            if (state != LifecycleState.NEW) {
                throw new IllegalStateException(
                    "Cannot start lifecycle in state " + state + "; create a new coordinator"
                );
            }
            transition(LifecycleState.STARTING);
            for (int index = 0; index < plan.size();) {
                var component = plan.get(index);
                int end = index + 1;
                if (component.parallelStart() && parallelStartLimit > 1) {
                    while (end < plan.size() && end - index < parallelStartLimit) {
                        var candidate = plan.get(end);
                        if (!candidate.parallelStart()
                            || candidate.dependencies().stream()
                                .anyMatch(
                                    dependency -> states.get(dependency) != LifecycleState.RUNNING
                                )) {
                            break;
                        }
                        end++;
                    }
                }
                boolean activated = end - index == 1
                    ? activate(component, interrupts)
                    : activateWave(plan.subList(index, end), interrupts);
                if (!activated) {
                    transition(LifecycleState.STOPPING);
                    deactivateAll(interrupts);
                    transition(LifecycleState.FAILED);
                    throw new LifecycleException(failures);
                }
                index = end;
            }
            transition(LifecycleState.RUNNING);
            return snapshot;
        } finally {
            interrupts.restore();
            operation.unlock();
        }
    }

    public LifecycleSnapshot stop() {
        enterOperation();
        var interrupts = new Interrupts();
        try {
            if (state.isTerminal()) {
                return snapshot;
            }
            if (state == LifecycleState.NEW) {
                transition(LifecycleState.STOPPED);
                return snapshot;
            }
            if (state != LifecycleState.RUNNING) {
                throw new IllegalStateException("Cannot stop lifecycle in state " + state);
            }
            transition(LifecycleState.STOPPING);
            deactivateAll(interrupts);
            transition(failures.isEmpty() ? LifecycleState.STOPPED : LifecycleState.FAILED);
            if (!failures.isEmpty()) {
                throw new LifecycleException(failures);
            }
            return snapshot;
        } finally {
            interrupts.restore();
            operation.unlock();
        }
    }

    @Override
    public void close() {
        stop();
    }

    private void enterOperation() {
        if (operation.isHeldByCurrentThread() || !operation.tryLock()) {
            throw new IllegalStateException(
                "Lifecycle operation already running; reentrant and concurrent changes are forbidden"
            );
        }
    }

    private boolean activate(LifecycleComponent component, Interrupts interrupts) {
        update(component.id(), LifecycleState.STARTING);
        var resources = new ResourceStack(owned);
        var context = new LifecycleContext(
            identity,
            component.id(),
            LifecyclePhase.START,
            component.timeouts().start(),
            nanoTime,
            resources
        );
        try {
            context.checkpoint();
            // The failed component also needs stop() if its start hook was entered.
            entered.push(new Activation(component, resources));
            component.lifecycle().start(context);
            context.checkpoint();
            update(component.id(), LifecycleState.RUNNING);
            return true;
        } catch (Throwable failure) {
            record(component.id(), LifecyclePhase.START, "start", failure, interrupts);
            update(component.id(), LifecycleState.FAILED);
            return false;
        } finally {
            context.invalidate();
        }
    }

    private record StartResult(
        Activation activation,
        boolean entered,
        Throwable failure
    ) {}

    /**
     * Every started hook is joined before rollback. Neither a sibling failure nor caller
     * interruption may retire resources while a worker still uses them. Indefinite hooks remain a
     * cooperative cancellation problem, like the serial lifecycle path.
     */
    private boolean activateWave(List<LifecycleComponent> wave, Interrupts interrupts) {
        if (Thread.currentThread().isInterrupted()) {
            var first = wave.getFirst();
            record(
                first.id(),
                LifecyclePhase.START,
                "start",
                new InterruptedException("Interrupted before parallel start"),
                interrupts
            );
            update(first.id(), LifecycleState.FAILED);
            return false;
        }
        var futures = new ArrayList<Future<StartResult>>(wave.size());
        boolean succeeded = true;
        InterruptedException interruption = null;
        for (var component : wave) {
            states.put(component.id(), LifecycleState.STARTING);
        }
        publish();
        try (var workers = Executors.newThreadPerTaskExecutor(
            Thread.ofVirtual().inheritInheritableThreadLocals(false).factory()
        )) {
            for (var component : wave) {
                futures.add(workers.submit(() -> startOnWorker(component)));
            }
            for (int i = 0; i < futures.size(); i++) {
                var component = wave.get(i);
                StartResult result;
                for (;;) {
                    try {
                        result = futures.get(i).get();
                        break;
                    } catch (InterruptedException interrupted) {
                        if (interruption == null) {
                            interruption = interrupted;
                        }
                    } catch (ExecutionException unexpected) {
                        // startOnWorker captures hook failures, including Error. This branch
                        // covers infrastructure errors before the hook was entered.
                        result = new StartResult(null, false, unexpected.getCause());
                        break;
                    }
                }
                if (result.entered()) {
                    entered.push(result.activation());
                }
                if (result.failure() == null) {
                    update(component.id(), LifecycleState.RUNNING);
                } else {
                    // A worker's own interrupt is not the caller's interrupt status.
                    failures.add(
                        new LifecycleFailure(
                            component.id(),
                            LifecyclePhase.START,
                            "start",
                            result.failure()
                        )
                    );
                    update(component.id(), LifecycleState.FAILED);
                    succeeded = false;
                }
            }
        }
        if (Thread.interrupted() && interruption == null) {
            interruption = new InterruptedException("Interrupted during parallel start");
        }
        if (interruption != null) {
            record(
                wave.getFirst().id(),
                LifecyclePhase.START,
                "join parallel start",
                interruption,
                interrupts
            );
            update(wave.getFirst().id(), LifecycleState.FAILED);
            succeeded = false;
        }
        return succeeded;
    }

    private StartResult startOnWorker(LifecycleComponent component) {
        var resources = new ResourceStack(owned);
        var context = new LifecycleContext(
            identity,
            component.id(),
            LifecyclePhase.START,
            component.timeouts().start(),
            nanoTime,
            resources
        );
        var activation = new Activation(component, resources);
        boolean entered = false;
        try {
            context.checkpoint();
            entered = true;
            component.lifecycle().start(context);
            context.checkpoint();
            return new StartResult(activation, true, null);
        } catch (Throwable failure) {
            return new StartResult(activation, entered, failure);
        } finally {
            context.invalidate();
        }
    }

    private void deactivateAll(Interrupts interrupts) {
        // Do not let an interrupted caller skip cleanup. Restore the flag before
        // returning/throwing.
        interrupts.capture();
        Activation activation;
        while ((activation = entered.poll()) != null) {
            deactivate(activation, interrupts);
        }
    }

    private void deactivate(Activation activation, Interrupts interrupts) {
        var component = activation.component();
        boolean failedBefore = states.get(component.id()) == LifecycleState.FAILED;
        int failureCount = failures.size();
        update(component.id(), LifecycleState.STOPPING);
        var context = new LifecycleContext(
            identity,
            component.id(),
            LifecyclePhase.STOP,
            component.timeouts().stop(),
            nanoTime,
            activation.resources()
        );
        try {
            component.lifecycle().stop(context);
            context.checkpoint();
        } catch (Throwable failure) {
            record(component.id(), LifecyclePhase.STOP, "stop", failure, interrupts);
        } finally {
            context.invalidate();
            interrupts.capture();
        }

        ResourceStack.Entry entry;
        while ((entry = activation.resources().poll()) != null) {
            String operationName = "close resource " + entry.name();
            long start = nanoTime.getAsLong();
            try {
                entry.resource().close();
                if (Thread.currentThread().isInterrupted()) {
                    throw new InterruptedException(
                        "Interrupted: " + component.id() + " " + operationName
                    );
                }
                if (nanoTime.getAsLong() - start >= component.timeouts().stop().toNanos()) {
                    throw new LifecycleTimeoutException(
                        component.id() + " " + operationName,
                        component.timeouts().stop()
                    );
                }
            } catch (Throwable failure) {
                record(
                    component.id(),
                    LifecyclePhase.RESOURCE_CLOSE,
                    operationName,
                    failure,
                    interrupts
                );
            } finally {
                activation.resources().release(entry);
                interrupts.capture();
            }
        }
        update(
            component.id(),
            failedBefore || failures.size() != failureCount
                ? LifecycleState.FAILED
                : LifecycleState.STOPPED
        );
    }

    private void record(
        NamespacedKey component,
        LifecyclePhase phase,
        String operationName,
        Throwable failure,
        Interrupts interrupts
    ) {
        interrupts.observe(failure);
        failures.add(new LifecycleFailure(component, phase, operationName, failure));
        publish();
    }

    private void transition(LifecycleState next) {
        state = next;
        // Preserve only identities/order and diagnostic data after termination, not lifecycle
        // hooks.
        if (next.isTerminal()) {
            plan = List.of();
        }
        publish();
    }

    private void update(NamespacedKey id, LifecycleState next) {
        states.put(id, next);
        publish();
    }

    private void publish() {
        snapshot = new LifecycleSnapshot(identity, state, states, failures);
    }

    /**
     * Track interruption across best-effort cleanup without losing the caller's interrupt signal.
     */
    private static final class Interrupts {
        private boolean interrupted;

        void observe(Throwable failure) {
            if (failure instanceof InterruptedException) {
                interrupted = true;
            }
        }

        void capture() {
            if (Thread.interrupted()) {
                interrupted = true;
            }
        }

        void restore() {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    public static final class Builder {
        private final MeteorIdentity identity;
        private final List<LifecycleComponent> components = new ArrayList<>();
        private int parallelStartLimit = Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors()));

        private Builder(MeteorIdentity identity) {
            this.identity = Objects.requireNonNull(identity, "identity");
        }

        public Builder add(LifecycleComponent component) {
            components.add(Objects.requireNonNull(component, "component"));
            return this;
        }

        public Builder add(NamespacedKey id, Lifecycle lifecycle, NamespacedKey... dependencies) {
            return add(LifecycleComponent.of(id, lifecycle, dependencies));
        }

        /** Limit independent, explicitly parallel-safe starts. 1 disables offloading. */
        public Builder parallelStartLimit(int limit) {
            if (limit < 1 || limit > 64) {
                throw new IllegalArgumentException("Parallel start limit must be in [1, 64]");
            }
            parallelStartLimit = limit;
            return this;
        }

        public LifecycleCoordinator build() {
            return build(System::nanoTime);
        }

        // Package-private deterministic monotonic clock for testing deadline boundaries.
        LifecycleCoordinator build(LongSupplier nanoTime) {
            return new LifecycleCoordinator(
                identity,
                LifecyclePlan.order(components),
                nanoTime,
                parallelStartLimit
            );
        }
    }
}
