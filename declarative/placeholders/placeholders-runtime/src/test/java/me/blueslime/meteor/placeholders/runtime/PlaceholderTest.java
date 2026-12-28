package me.blueslime.meteor.placeholders.runtime;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import me.blueslime.meteor.placeholders.api.*;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.core.concurrency.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

class PlaceholderTest {
    final NamespacedKey owner = NamespacedKey.parse("test:placeholder");
    final PlaceholderContext context = PlaceholderContext.empty();

    @Test
    void cachedOnlyAndExpiry() throws Exception {
        var calls = new AtomicInteger();
        var clock = new AtomicLong();
        var d = new PlaceholderDefinition(
            "online",
            PlaceholderDefinition.Scope.STATIC,
            PlaceholderDefinition.Affinity.CALLER,
            Duration.ofNanos(10),
            Duration.ofNanos(5),
            "?",
            c -> "v" + calls.incrementAndGet()
        );
        try (var ex = TaskExecutor.io("test", TaskLimits.of(1, 4));
            var p = new PlaceholderRuntime(List.of(d), ex, owner, 4, clock::get)) {
            assertEquals("?", p.cached("online", context).orElseThrow());
            assertEquals(0, calls.get());
            assertEquals("v1", p.refreshCaller("online", context));
            clock.set(11);
            assertEquals("v1", p.cached("online", context).orElseThrow());
            clock.set(15);
            assertEquals("?", p.cached("online", context).orElseThrow());
            assertEquals("v2", p.refreshCaller("online", context));
            assertThrows(IllegalArgumentException.class, () -> p.refreshAsync("online", context));
        }
    }

    @Test
    void deduplicatesAsync() throws Exception {
        var count = new AtomicInteger();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var d = new PlaceholderDefinition(
            "remote",
            PlaceholderDefinition.Scope.STATIC,
            PlaceholderDefinition.Affinity.ASYNC,
            Duration.ofSeconds(5),
            Duration.ZERO,
            "?",
            c -> {
                count.incrementAndGet();
                entered.countDown();
                release.await();
                return "ok";
            }
        );
        try (var ex = TaskExecutor.io("test", TaskLimits.of(2, 4));
            var p = new PlaceholderRuntime(List.of(d), ex, owner, 4)) {
            var a = p.refreshAsync("remote", context);
            try {
                assertTrue(entered.await(2, TimeUnit.SECONDS));
                var b = p.refreshAsync("remote", context);
                assertEquals("?", p.cached("remote", context).orElseThrow());
                release.countDown();
                assertEquals("ok", a.toCompletableFuture().get(2, TimeUnit.SECONDS));
                assertEquals("ok", b.toCompletableFuture().get(2, TimeUnit.SECONDS));
                assertEquals(1, count.get());
            } finally {
                release.countDown();
            }
        }
    }

    @Test
    void playerIsolation() throws Exception {
        var d = new PlaceholderDefinition(
            "name",
            PlaceholderDefinition.Scope.PLAYER,
            PlaceholderDefinition.Affinity.CALLER,
            Duration.ofSeconds(5),
            Duration.ZERO,
            "?",
            c -> c.player().orElseThrow().toString()
        );
        try (var ex = TaskExecutor.io("test", TaskLimits.of(1, 4));
            var p = new PlaceholderRuntime(List.of(d), ex, owner, 1)) {
            var a = new PlaceholderContext(
                Optional.of(UUID.randomUUID()),
                Optional.empty(),
                Optional.empty(),
                Map.of()
            );
            var b = new PlaceholderContext(
                Optional.of(UUID.randomUUID()),
                Optional.empty(),
                Optional.empty(),
                Map.of()
            );
            p.refreshCaller("name", a);
            assertEquals("?", p.cached("name", b).orElseThrow());
            p.refreshCaller("name", b);
            assertEquals("?", p.cached("name", a).orElseThrow());
        }
    }
}
