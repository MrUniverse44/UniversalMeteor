package me.blueslime.meteor.messaging.channels;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.messaging.runtime.*;
import me.blueslime.meteor.serialization.api.*;
import org.junit.jupiter.api.Test;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import static org.junit.jupiter.api.Assertions.*;

class ChannelTest {
    static final NamespacedKey A = NamespacedKey.parse("test:a"),
        B = NamespacedKey.parse("test:b"),
        C = NamespacedKey.parse("test:c");
    static final NamespacedKey TEXT = NamespacedKey.parse("test:text"),
        OBJECT = NamespacedKey.parse("test:object");

    static final class Listener {
        final BlockingQueue<ChannelEvent<?>> received = new LinkedBlockingQueue<>();

        @ChannelListener
        private void got(ChannelEvent<?> event) {
            received.add(event);
        }
    }

    @Test
    void typedChannelsAnnotatedListenersMultiBusAndExactRegistration() throws Exception {
        var text = new TextChannel(TEXT, 1, Duration.ofSeconds(5));
        var object = new ObjectChannel<>(OBJECT, 1, Duration.ofSeconds(5), Codecs.INT);
        try (var one = new LocalBroker();
            var two = new LocalBroker();
            var a = MessagingRuntime.open(A, one.endpoint("a"), MessagingLimits.defaults());
            var b = MessagingRuntime.open(B, one.endpoint("b"), MessagingLimits.defaults());
            var other = MessagingRuntime.open(A, two.endpoint("a"), MessagingLimits.defaults());
            var c = MessagingRuntime.open(C, two.endpoint("c"), MessagingLimits.defaults());
            var registry = new ChannelRegistry(4, 3)) {
            var listener = new Listener();
            try (var handle = registry.registerAnnotated(text, listener);
                var objectHandle = registry.register(object, e -> listener.received.add(e))) {
                var old = registry.addMessenger(b);
                registry.removeMessenger(b);
                var fresh = registry.addMessenger(b);
                old.close();
                try (fresh;
                    var third = registry.addMessenger(c)) {
                    text.send(a, Optional.of(B), Optional.of("destination"), "hello", "world")
                        .toCompletableFuture()
                        .get(3, TimeUnit.SECONDS);
                    var event = listener.received.poll(3, TimeUnit.SECONDS);
                    assertNotNull(event);
                    assertEquals(B, event.receiver());
                    assertEquals(List.of("hello", "world"), event.payload().messages());
                    object.send(other, Optional.of(C), 42, Optional.empty(), "notice")
                        .toCompletableFuture()
                        .get(3, TimeUnit.SECONDS);
                    var typed = listener.received.poll(3, TimeUnit.SECONDS);
                    assertNotNull(typed);
                    assertEquals(42, typed.payload().object().orElseThrow());
                    assertEquals(C, typed.receiver());
                }
            }
            text.send(a, Optional.of(B), Optional.empty(), "retired")
                .toCompletableFuture()
                .get(3, TimeUnit.SECONDS);
            assertNull(listener.received.poll(150, TimeUnit.MILLISECONDS));
        }
    }

    @Test
    void explicitLegacyMappingAndCacheTtlReplacement() {
        var raw = DataValue.object(
            Map.of(
                "type",
                DataValue.string("object"),
                "class",
                DataValue.string("old.Credits"),
                "data",
                DataValue.number(3),
                "messages",
                DataValue.array(List.of(DataValue.string("hello")))
            )
        );
        var mapped = LegacyChannelBridge.object(raw, Set.of("old.Credits"), Codecs.INT);
        assertEquals(3, mapped.object().orElseThrow());
        assertThrows(
            SecurityException.class,
            () -> LegacyChannelBridge.object(raw, Set.of("other"), Codecs.INT)
        );
        var channel = new ObjectChannel<>(OBJECT, 1, Duration.ofSeconds(5), Codecs.INT);
        var stamp = Instant.now();
        var one = LegacyChannelBridge.envelope(
            A,
            Optional.of(B),
            channel,
            mapped,
            "stream",
            "1-0",
            stamp
        );
        var two = LegacyChannelBridge.envelope(
            A,
            Optional.of(B),
            channel,
            mapped,
            "stream",
            "1-0",
            stamp
        );
        assertEquals(one, two);
        assertNotEquals(
            one.id(),
            LegacyChannelBridge.envelope(
                A,
                Optional.of(B),
                channel,
                mapped,
                "stream",
                "2-0",
                stamp
            )
                .id()
        );
        assertEquals(List.of("raw"), LegacyChannelBridge.text(DataValue.string("raw")).messages());
        var clock = new AtomicLong();
        var cache = new ChannelCache<String, Integer>(2, clock::get);
        cache.put("a", 1, Duration.ofNanos(5));
        clock.set(3);
        cache.put("a", 2, Duration.ofNanos(10));
        clock.set(6);
        assertEquals(2, cache.get("a").orElseThrow());
        cache.put("b", 3, Duration.ZERO);
        cache.get("a");
        assertEquals("b", cache.put("c", 4, Duration.ZERO).evicted().orElseThrow());
        clock.set(13);
        assertFalse(cache.contains("a"));
        assertEquals(1, cache.size());
    }
}
