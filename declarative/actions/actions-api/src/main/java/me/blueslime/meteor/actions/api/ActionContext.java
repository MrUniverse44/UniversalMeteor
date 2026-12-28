package me.blueslime.meteor.actions.api;

import me.blueslime.meteor.expressions.api.Expression.Value;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** Detached per-invocation scope. Native SDK handles are deliberately absent. */
public final class ActionContext {
    private final UUID invocationId = UUID.randomUUID();
    private final AtomicBoolean started = new AtomicBoolean();
    private final Optional<UUID> player;
    private final Map<String, Value> base, temporary = new HashMap<>();
    private volatile Map<String, Value> variables;
    private final Map<String, String> attributes;
    private final AtomicBoolean cancelled = new AtomicBoolean();
    private final Map<String, UUID> claims = new HashMap<>();
    private final Map<Object, Runnable> cancellationActions = new LinkedHashMap<>();

    public ActionContext(
        Optional<UUID> player,
        Map<String, Value> values,
        Map<String, String> attributes
    ) {
        this.player = Objects.requireNonNull(player);
        base = Map.copyOf(values);
        variables = base;
        this.attributes = Map.copyOf(attributes);
        if (base.size() > 256 || this.attributes.size() > 128) {
            throw new IllegalArgumentException("Context size");
        }
    }

    public static ActionContext player(UUID id, Map<String, Value> variables) {
        return new ActionContext(Optional.of(id), variables, Map.of());
    }

    public UUID invocationId() {
        return invocationId;
    }

    public boolean begin() {
        return !cancelled() && started.compareAndSet(false, true);
    }

    public Optional<UUID> player() {
        return player;
    }

    public UUID requirePlayer() {
        return player.orElseThrow(() -> new IllegalStateException("Action requires a player"));
    }

    public Map<String, String> attributes() {
        return attributes;
    }

    /** Stable immutable snapshot. Read operations do not copy unchanged variables. */
    public Map<String, Value> variables() {
        return variables;
    }

    public synchronized void set(String key, Value value) {
        check();
        validName(key);
        Objects.requireNonNull(value);
        if (!temporary.containsKey(key) && temporary.size() >= 256) {
            throw new IllegalStateException("Temporary variable limit");
        }
        temporary.put(key, value);
        snapshot();
    }

    public synchronized void clear(String key) {
        check();
        validName(key);
        if (temporary.remove(key) != null) {
            snapshot();
        }
    }

    private void snapshot() {
        if (temporary.isEmpty()) {
            variables = base;
        } else {
            var copy = new HashMap<>(base);
            copy.putAll(temporary);
            variables = Map.copyOf(copy);
        }
    }

    private static void validName(String key) {
        if (!Objects.requireNonNull(key).matches("[a-zA-Z_][a-zA-Z_0-9.]{0,127}")) {
            throw new IllegalArgumentException("Invalid variable name");
        }
    }

    public boolean cancelled() {
        return cancelled.get();
    }

    public void check() {
        if (cancelled() || Thread.currentThread().isInterrupted()) {
            throw new java.util.concurrent.CancellationException("Action cancelled");
        }
    }

    /** Invocation-private identifier ownership, independent of user variables. */
    public synchronized void claim(String identifier) {
        reserveClaim(identifier);
    }

    /** New generation every time an invocation-private alias is reserved. */
    public synchronized UUID reserveClaim(String identifier) {
        check();
        Objects.requireNonNull(identifier);
        if (identifier.length() > 256 || claims.size() >= 4096) {
            throw new IllegalStateException("Action claim limit");
        }
        UUID generation = UUID.randomUUID();
        if (claims.putIfAbsent(identifier, generation) != null) {
            throw new IllegalStateException("Identifier already claimed: " + identifier);
        }
        return generation;
    }

    public synchronized Optional<UUID> claimed(String identifier) {
        return Optional.ofNullable(claims.get(Objects.requireNonNull(identifier)));
    }

    public synchronized boolean release(String identifier, UUID expectedGeneration) {
        return claims.remove(
            Objects.requireNonNull(identifier),
            Objects.requireNonNull(expectedGeneration)
        );
    }

    public synchronized void release(String identifier) {
        claims.remove(Objects.requireNonNull(identifier));
    }

    /**
     * Register an idempotent nonblocking cleanup owned by its effect transport. Returns a removable
     * registration.
     */
    public AutoCloseable onCancel(Runnable cleanup) {
        Objects.requireNonNull(cleanup);
        Object key = new Object();
        boolean runNow;
        synchronized (this) {
            runNow = cancelled();
            if (!runNow) {
                if (cancellationActions.size() >= 4096) {
                    throw new IllegalStateException("Action cleanup limit");
                }
                cancellationActions.put(key, cleanup);
            }
        }
        if (runNow) {
            cleanup.run();
        }
        return () -> {
            synchronized (this) {
                cancellationActions.remove(key);
            }
        };
    }

    public boolean cancel() {
        List<Runnable> cleanups;
        synchronized (this) {
            if (!cancelled.compareAndSet(false, true)) {
                return false;
            }
            cleanups = List.copyOf(cancellationActions.values());
            cancellationActions.clear();
        }
        RuntimeException failure = null;
        for (var cleanup : cleanups) {
            try {
                cleanup.run();
            } catch (RuntimeException e) {
                if (failure == null) {
                    failure = e;
                } else {
                    failure.addSuppressed(e);
                }
            }
        }
        if (failure != null) {
            Thread.currentThread()
                .getUncaughtExceptionHandler()
                .uncaughtException(Thread.currentThread(), failure);
        }
        return true;
    }
}
