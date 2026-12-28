package me.blueslime.meteor.placeholders.runtime;

import me.blueslime.meteor.placeholders.api.*;
import me.blueslime.meteor.core.concurrency.*;
import me.blueslime.meteor.core.api.NamespacedKey;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.LongSupplier;

/** Bounded LRU cache, coalesced refresh, explicit provider affinity. Close drains owned workers. */
public final class PlaceholderRuntime implements PlaceholderLookup, AutoCloseable {
    private record Key(
        String id,
        Object scope
    ) {}

    private record Entry(
        String value,
        long time
    ) {}

    private final Map<String, PlaceholderDefinition> definitions;
    private final LinkedHashMap<Key, Entry> cache = new LinkedHashMap<>(16, .75f, true);
    private final Map<Key, CompletableFuture<String>> pending = new HashMap<>();
    private final TaskScope workers;
    private final int capacity;
    private final LongSupplier clock;
    private boolean closed;

    public PlaceholderRuntime(
        Collection<PlaceholderDefinition> providers,
        TaskExecutor executor,
        NamespacedKey owner,
        int capacity
    ) {
        this(providers, executor, owner, capacity, System::nanoTime);
    }

    public PlaceholderRuntime(
        Collection<PlaceholderDefinition> providers,
        TaskExecutor executor,
        NamespacedKey owner,
        int capacity,
        LongSupplier clock
    ) {
        if (capacity < 1 || capacity > 100000) {
            throw new IllegalArgumentException("Invalid cache capacity");
        }
        Map<String, PlaceholderDefinition> defs = new HashMap<>();
        for (var p : providers) {
            if (defs.putIfAbsent(p.id(), p) != null) {
                throw new IllegalArgumentException("Duplicate provider " + p.id());
            }
        }
        definitions = Map.copyOf(defs);
        this.capacity = capacity;
        this.clock = Objects.requireNonNull(clock);
        workers = executor.openScope(owner);
    }

    private Key key(PlaceholderDefinition d, PlaceholderContext c) {
        Object scope = switch (d.scope()) {
        case STATIC -> "static";
        case PLAYER ->
            c.player()
                .orElseThrow(
                    () -> new IllegalArgumentException("Player required")
                );
        case SERVER ->
            c.server()
                .orElseThrow(
                    () -> new IllegalArgumentException("Server required")
                );
        case NETWORK ->
            c.network()
                .orElseThrow(
                    () -> new IllegalArgumentException("Network required")
                );
        case CONTEXT -> c;
        };
        return new Key(d.id(), scope);
    }

    private PlaceholderDefinition definition(String id) {
        return Objects.requireNonNull(definitions.get(id), "Unknown placeholder " + id);
    }

    private Entry usable(Key key, PlaceholderDefinition d, long max) {
        var e = cache.get(key);
        return e != null && clock.getAsLong() - e.time() < max ? e : null;
    }

    @Override
    public synchronized Optional<String> cached(String id, PlaceholderContext c) {
        var d = definitions.get(id);
        if (d == null || closed) {
            return Optional.empty();
        }
        try {
            var e = usable(key(d, c), d, d.ttl().plus(d.staleFor()).toNanos());
            return Optional.of(e == null ? d.fallback() : e.value());
        } catch (IllegalArgumentException ex) {
            return Optional.of(d.fallback());
        }
    }

    /** Caller-affine provider: invoke only on the caller's explicitly correct native thread. */
    public String refreshCaller(String id, PlaceholderContext c) throws Exception {
        var d = definition(id);
        if (d.affinity() != PlaceholderDefinition.Affinity.CALLER) {
            throw new IllegalArgumentException("Wrong provider affinity");
        }
        Key k = key(d, c);
        CompletableFuture<String> f;
        synchronized (this) {
            ensureOpen();
            var fresh = usable(k, d, d.ttl().toNanos());
            if (fresh != null) {
                return fresh.value();
            }
            if (pending.containsKey(k)) {
                throw new IllegalStateException("Caller refresh already running");
            }
            f = admit(k);
        }
        try {
            String value = validate(d.provider().resolve(c));
            finish(k, f, value, null);
            return value;
        } catch (Exception ex) {
            finish(k, f, null, ex);
            throw ex;
        } catch (Error ex) {
            finish(k, f, null, ex);
            throw ex;
        }
    }

    public CompletionStage<String> refreshAsync(String id, PlaceholderContext c) {
        var d = definition(id);
        if (d.affinity() != PlaceholderDefinition.Affinity.ASYNC) {
            throw new IllegalArgumentException("Wrong provider affinity");
        }
        Key k = key(d, c);
        CompletableFuture<String> f;
        synchronized (this) {
            ensureOpen();
            var fresh = usable(k, d, d.ttl().toNanos());
            if (fresh != null) {
                return CompletableFuture.completedStage(fresh.value());
            }
            var existing = pending.get(k);
            if (existing != null) {
                return existing.minimalCompletionStage();
            }
            f = admit(k);
        }
        try {
            workers.submit(token -> validate(d.provider().resolve(c)))
                .result()
                .whenComplete(
                    (r, error) -> {
                        if (error != null) {
                            finish(k, f, null, error);
                            return;
                        }
                        try {
                            finish(k, f, r.orThrow(), null);
                        } catch (RuntimeException ex) {
                            finish(k, f, null, ex);
                        }
                    }
                );
        } catch (RuntimeException ex) {
            finish(k, f, null, ex);
        }
        return f.minimalCompletionStage();
    }

    private void ensureOpen() {
        if (closed) {
            throw new RejectedExecutionException("Placeholder runtime closed");
        }
    }

    private CompletableFuture<String> admit(Key k) {
        if (pending.size() >= capacity) {
            throw new RejectedExecutionException("Placeholder refresh capacity");
        }
        var f = new CompletableFuture<String>();
        pending.put(k, f);
        return f;
    }

    private static String validate(String s) {
        if (Objects.requireNonNull(s).length() > 16384) {
            throw new IllegalArgumentException("Placeholder output too large");
        }
        return s;
    }

    private void finish(Key k, CompletableFuture<String> f, String v, Throwable error) {
        synchronized (this) {
            pending.remove(k, f);
            if (!closed && error == null) {
                cache.put(k, new Entry(v, clock.getAsLong()));
                while (cache.size() > capacity) {
                    cache.pollFirstEntry();
                }
            }
            notifyAll();
        }
        if (error == null) {
            f.complete(v);
        } else {
            f.completeExceptionally(error);
        }
    }

    @Override
    public void close() {
        synchronized (this) {
            closed = true;
            cache.clear();
        }
        workers.close();
        synchronized (this) {
            if (!pending.isEmpty()) {
                throw new IllegalStateException(
                    "Caller refresh or completion still active; retry close after retirement"
                );
            }
        }
    }
}
