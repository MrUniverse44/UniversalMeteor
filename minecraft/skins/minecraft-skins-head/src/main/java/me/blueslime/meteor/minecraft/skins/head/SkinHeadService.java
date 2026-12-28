package me.blueslime.meteor.minecraft.skins.head;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.core.concurrency.*;
import me.blueslime.meteor.minecraft.skins.api.*;
import me.blueslime.meteor.minecraft.skins.runtime.SkinHeadArt;
import me.blueslime.meteor.text.api.Text;
import java.net.URI;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.io.IOException;

/**
 * Optional, texture-keyed rendering cache. No player-native handles or network work on caller
 * threads.
 */
public final class SkinHeadService implements AutoCloseable {
    @FunctionalInterface
    public interface ImageSource {
        byte[] load(SkinTexture texture) throws Exception;
    }

    private record Entry(
        SkinHeadArt.Variants value,
        long deadline
    ) {}

    private final SkinService skins;
    private final ImageSource images;
    private final TaskScope scope;
    private final int capacity;
    private final long ttl;
    private final Map<URI, CompletableFuture<SkinHeadArt.Variants>> active = new HashMap<>();
    private final LinkedHashMap<URI, Entry> cache = new LinkedHashMap<>(16, .75f, true);
    private boolean closed;

    public SkinHeadService(
        SkinService skins,
        ImageSource images,
        TaskExecutor io,
        NamespacedKey owner,
        int capacity,
        Duration ttl
    ) {
        this.skins = Objects.requireNonNull(skins);
        this.images = Objects.requireNonNull(images);
        if (capacity < 1
            || capacity > 10000
            || ttl.isNegative()
            || ttl.isZero()
            || ttl.compareTo(Duration.ofDays(30)) > 0) {
            throw new IllegalArgumentException("Invalid skin head cache limits");
        }
        this.capacity = capacity;
        this.ttl = ttl.toNanos();
        scope = io.openScope(owner);
    }

    /** Resolves from configured providers first. No blocking wait or nested worker joins. */
    public CompletionStage<Optional<List<Text>>> resolve(SkinRequest request, boolean hat) {
        synchronized (this) {
            if (closed) {
                return CompletableFuture.failedStage(
                    new IllegalStateException("Skin head service closed")
                );
            }
        }
        return skins.resolve(request)
            .thenCompose(
                texture -> texture.isEmpty()
                    ? CompletableFuture.completedStage(Optional.empty())
                    : resolveTexture(texture.orElseThrow(), hat)
                        .thenApply(Optional::of)
            );
    }

    public synchronized Optional<List<Text>> cached(SkinTexture texture, boolean hat) {
        if (closed) {
            return Optional.empty();
        }
        var entry = cache.get(texture.url());
        if (entry == null) {
            return Optional.empty();
        }
        if (System.nanoTime() - entry.deadline() >= 0) {
            cache.remove(texture.url());
            return Optional.empty();
        }
        return Optional.of(entry.value().select(hat));
    }

    public synchronized CompletionStage<List<Text>> resolveTexture(
        SkinTexture texture,
        boolean hat
    ) {
        Objects.requireNonNull(texture);
        if (closed) {
            return CompletableFuture.failedStage(
                new IllegalStateException("Skin head service closed")
            );
        }
        var cached = cached(texture, hat);
        if (cached.isPresent()) {
            return CompletableFuture.completedStage(cached.orElseThrow());
        }
        URI key = texture.url();
        var previous = active.get(key);
        if (previous != null) {
            return previous.minimalCompletionStage().thenApply(result -> result.select(hat));
        }
        if (active.size() >= capacity) {
            return CompletableFuture.failedStage(
                new RejectedExecutionException("Skin head cache capacity")
            );
        }
        var result = new CompletableFuture<SkinHeadArt.Variants>();
        active.put(key, result);
        try {
            var task = scope.submit(
                token -> {
                    token.checkpoint();
                    byte[] bytes = Objects.requireNonNull(images.load(texture));
                    token.checkpoint();
                    if (bytes.length > 262144) {
                        throw new IOException("Skin image exceeds byte limit");
                    }
                    return SkinHeadArt.renderBoth(bytes);
                }
            );
            task.result()
                .whenComplete(
                    (out, error) -> {
                        SkinHeadArt.Variants rendered = null;
                        Throwable failure = error;
                        try {
                            if (failure == null) {
                                rendered = out.orThrow();
                            }
                        } catch (Throwable t) {
                            failure = t;
                        }
                        synchronized (this) {
                            active.remove(key, result);
                            if (failure == null && !closed) {
                                cache.put(
                                    key,
                                    new Entry(rendered, System.nanoTime() + ttl)
                                );
                                while (cache.size() > capacity) {
                                    cache.pollFirstEntry();
                                }
                            }
                        }
                        if (failure != null) {
                            result.completeExceptionally(failure);
                        } else {
                            result.complete(rendered);
                        }
                    }
                );
        } catch (RuntimeException e) {
            active.remove(key, result);
            result.completeExceptionally(e);
        }
        return result.minimalCompletionStage().thenApply(value -> value.select(hat));
    }

    @Override
    public void close() {
        synchronized (this) {
            closed = true;
            cache.clear();
        }
        scope.close();
    }
}
