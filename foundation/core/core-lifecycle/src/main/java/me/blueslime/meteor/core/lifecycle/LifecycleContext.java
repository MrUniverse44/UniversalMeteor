package me.blueslime.meteor.core.lifecycle;

import me.blueslime.meteor.core.api.MeteorIdentity;
import me.blueslime.meteor.core.api.NamespacedKey;

import java.time.Duration;
import java.util.Objects;
import java.util.function.LongSupplier;

/**
 * Callback-scoped context. Only the executing callback thread may register resources.
 * Identity/phase are informational. Checkpoint(), remainingTime() and own() are valid within the
 * hook. Never retain the context as a service locator.
 */
public final class LifecycleContext {
    private final MeteorIdentity identity;
    private final NamespacedKey component;
    private final LifecyclePhase phase;
    private final Duration budget;
    private final long startNanos;
    private final LongSupplier nanoTime;
    private final ResourceStack resources;
    private final Thread callbackThread = Thread.currentThread();
    private boolean active = true;

    LifecycleContext(
        MeteorIdentity identity,
        NamespacedKey component,
        LifecyclePhase phase,
        Duration budget,
        LongSupplier nanoTime,
        ResourceStack resources
    ) {
        this.identity = identity;
        this.component = component;
        this.phase = phase;
        this.budget = budget;
        this.nanoTime = nanoTime;
        this.resources = resources;
        this.startNanos = nanoTime.getAsLong();
    }

    public MeteorIdentity identity() {
        return identity;
    }

    public NamespacedKey component() {
        return component;
    }

    public LifecyclePhase phase() {
        return phase;
    }

    public Duration budget() {
        return budget;
    }

    public Duration remainingTime() {
        requireActive();
        long elapsed = nanoTime.getAsLong() - startNanos;
        return Duration.ofNanos(Math.max(0L, budget.toNanos() - Math.max(0L, elapsed)));
    }

    public boolean isTimedOut() {
        return remainingTime().isZero();
    }

    /** Cooperatively observe interruption and elapsed budget. */
    public void checkpoint() throws InterruptedException {
        requireActive();
        if (Thread.currentThread().isInterrupted()) {
            throw new InterruptedException("Interrupted: " + component + " " + phase);
        }
        checkTimeout();
    }

    /**
     * Transfer one resource into this activation. Register immediately after acquiring it. Returns
     * the same instance. Duplicate identity ownership (even under a different name) in this
     * coordinator is rejected. Do not transfer a resource owned by another coordinator.
     */
    public <T extends AutoCloseable> T own(String name, T resource) {
        requireActive();
        if (phase != LifecyclePhase.START) {
            throw new IllegalStateException("Resources may only be acquired during start");
        }
        Objects.requireNonNull(name, "name");
        if (name.isBlank()) {
            throw new IllegalArgumentException("Resource name must not be blank");
        }
        resources.push(name, Objects.requireNonNull(resource, "resource"));
        return resource;
    }

    public <T extends AutoCloseable> T own(T resource) {
        Objects.requireNonNull(resource, "resource");
        return own(resource.getClass().getName(), resource);
    }

    public void defer(String name, ManagedResource cleanup) {
        own(name, cleanup);
    }

    private void requireActive() {
        if (Thread.currentThread() != callbackThread) {
            throw new IllegalStateException("Lifecycle context belongs to the callback thread");
        }
        if (!active) {
            throw new IllegalStateException("Lifecycle context is no longer active");
        }
    }

    void checkTimeout() {
        if (isTimedOut()) {
            throw new LifecycleTimeoutException(component + " " + phase, budget);
        }
    }

    void invalidate() {
        active = false;
    }
}
