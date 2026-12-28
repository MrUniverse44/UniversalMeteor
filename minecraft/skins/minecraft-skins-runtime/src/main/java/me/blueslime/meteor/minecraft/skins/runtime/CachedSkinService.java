package me.blueslime.meteor.minecraft.skins.runtime;

import me.blueslime.meteor.minecraft.skins.api.*;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.core.concurrency.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;

/** Bounded TTL/negative cache, coalesced misses and isolated cancellable I/O. */
public final class CachedSkinService implements SkinService {
    private record Entry(
        Optional<SkinTexture> skin,
        long expires
    ) {}

    private final TaskScope scope;
    private final List<SkinProvider> providers;
    private final int max;
    private final long positive, negative;
    private final LinkedHashMap<SkinRequest, Entry> cache = new LinkedHashMap<>(16, .75f, true);
    private final Map<SkinRequest, CompletableFuture<Optional<SkinTexture>>> inflight = new HashMap<>();
    private boolean closed;
    private int active;

    public CachedSkinService(
        TaskExecutor io,
        NamespacedKey owner,
        List<SkinProvider> providers,
        int max,
        Duration positive,
        Duration negative
    ) {
        if (max < 1
            || max > 100000
            || positive.isNegative()
            || positive.isZero()
            || negative.isNegative()
            || negative.isZero()
            || positive.compareTo(Duration.ofDays(30)) > 0
            || negative.compareTo(Duration.ofDays(1)) > 0) {
            throw new IllegalArgumentException("Invalid cache limits");
        }
        this.providers = List.copyOf(providers);
        this.max = max;
        this.positive = positive.toNanos();
        this.negative = negative.toNanos();
        scope = io.openScope(owner);
    }

    private Entry lookup(SkinRequest key) {
        Entry e = cache.get(key);
        if (e != null && e.expires() - System.nanoTime() <= 0) {
            cache.remove(key);
            return null;
        }
        return e;
    }

    @Override
    public synchronized Optional<SkinTexture> cached(SkinRequest key) {
        Objects.requireNonNull(key);
        if (key instanceof SkinRequest.Texture t) {
            return Optional.of(t.value());
        }
        Entry e = lookup(key);
        return e == null ? Optional.empty() : e.skin();
    }

    @Override
    public synchronized CompletionStage<Optional<SkinTexture>> resolve(SkinRequest key) {
        Objects.requireNonNull(key);
        if (closed) {
            return CompletableFuture.failedFuture(new IllegalStateException("Skin service closed"));
        }
        if (key instanceof SkinRequest.Texture t) {
            return CompletableFuture.completedFuture(Optional.of(t.value()));
        }
        var entry = lookup(key);
        if (entry != null) {
            return CompletableFuture.completedFuture(entry.skin());
        }
        var existing = inflight.get(key);
        if (existing != null) {
            return existing.minimalCompletionStage();
        }
        if (active >= max) {
            return CompletableFuture.failedFuture(
                new RejectedExecutionException("Skin request limit")
            );
        }
        var result = new CompletableFuture<Optional<SkinTexture>>();
        inflight.put(key, result);
        active++;
        TaskHandle<Optional<SkinTexture>> task;
        try {
            task = scope.submit(
                token -> {
                    for (var provider : providers) {
                        token.checkpoint();
                        var skin = Objects.requireNonNull(provider.find(key));
                        if (skin.isPresent()) {
                            return skin;
                        }
                    }
                    return Optional.<SkinTexture>empty();
                }
            );
        } catch (RuntimeException e) {
            inflight.remove(key, result);
            active--;
            result.completeExceptionally(e);
            return result.minimalCompletionStage();
        }
        task.result()
            .whenComplete(
                (out, error) -> {
                    Optional<SkinTexture> skin = null;
                    Throwable failure = error;
                    try {
                        if (failure == null) {
                            skin = out.orThrow();
                        }
                    } catch (Throwable t) {
                        failure = t;
                    }
                    synchronized (this) {
                        if (failure == null && !closed && inflight.get(key) == result) {
                            cache.put(
                                key,
                                new Entry(
                                    skin,
                                    System.nanoTime()
                                        + (skin.isPresent()
                                            ? positive
                                            : negative)
                                )
                            );
                            while (cache.size() > max) {
                                cache.pollFirstEntry();
                            }
                        }
                        inflight.remove(key, result);
                        active--;
                    }
                    if (failure == null) {
                        result.complete(skin);
                    } else {
                        result.completeExceptionally(failure);
                    }
                }
            );
        return result.minimalCompletionStage();
    }

    @Override
    public synchronized void invalidate(SkinRequest key) {
        cache.remove(key);
        inflight.remove(key);
    }

    @Override
    public void close() {
        synchronized (this) {
            closed = true;
            cache.clear();
            inflight.clear();
        }
        scope.close();
    }
}
