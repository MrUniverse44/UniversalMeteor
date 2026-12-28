package me.blueslime.meteor.quality.integration;

import me.blueslime.meteor.messaging.runtime.*;
import me.blueslime.meteor.minecraft.network.messaging.*;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import me.blueslime.meteor.messaging.api.*;
import me.blueslime.meteor.serialization.api.*;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.testkit.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

class MessagingRuntimeTest {
    final NamespacedKey A = NamespacedKey.parse("test:a"),
        B = NamespacedKey.parse("test:b"),
        C = NamespacedKey.parse("test:c");
    final MessageTopic<String> event = new MessageTopic<>(NamespacedKey.parse("test:event"), 1, Codecs.STRING);
    final RequestTopic<String, String> request = new RequestTopic<>(
        NamespacedKey.parse("test:request"),
        1,
        Codecs.STRING,
        Codecs.STRING
    );

    @Test
    void requestDedupAndRetry() throws Exception {
        try (var broker = new InMemoryBroker();
            var a = MessagingRuntime.open(A, broker.endpoint("a"), MessagingLimits.defaults());
            var b = MessagingRuntime.open(
                B,
                broker.endpoint("b"),
                MessagingLimits.defaults()
            )) {
            broker.duplicateDeliveries(3);
            broker.failNextPublications(1);
            var calls = new AtomicInteger();
            try (var sub = b.respond(
                request,
                (m, s) -> {
                    calls.incrementAndGet();
                    return s.toUpperCase(Locale.ROOT);
                }
            )) {
                assertEquals(
                    "HI",
                    a.request(B, request, "hi", Duration.ofSeconds(2))
                        .toCompletableFuture()
                        .get(3, TimeUnit.SECONDS)
                );
                assertEquals(1, calls.get());
                Await.until(Duration.ofSeconds(2), () -> b.stats().duplicates() > 0);
            }
        }
    }

    @Test
    void timeoutAndWrongVersion() throws Exception {
        try (var broker = new InMemoryBroker();
            var a = MessagingRuntime.open(A, broker.endpoint("a"), MessagingLimits.defaults());
            var b = MessagingRuntime.open(
                B,
                broker.endpoint("b"),
                MessagingLimits.defaults()
            )) {
            broker.partition("b", true);
            var f = a.request(B, request, "hi", Duration.ofMillis(200)).toCompletableFuture();
            var ex = assertThrows(ExecutionException.class, () -> f.get(2, TimeUnit.SECONDS));
            assertInstanceOf(TimeoutException.class, ex.getCause());
            broker.partition("b", false);
            try (var sub = b.respond(
                new RequestTopic<>(request.key(), 2, Codecs.STRING, Codecs.STRING),
                (m, s) -> s
            )) {
                assertThrows(
                    ExecutionException.class,
                    () -> a.request(B, request, "hi", Duration.ofSeconds(1))
                        .toCompletableFuture()
                        .get(2, TimeUnit.SECONDS)
                );
            }
        }
    }

    @Test
    void boundedPendingAndPhysicalSubscriptionDrain() throws Exception {
        var base = MessagingLimits.defaults();
        var one = new MessagingLimits(
            base.maxBytes(),
            base.parallelism(),
            base.maxInbound(),
            base.maxOutbound(),
            1,
            base.maxSubscriptions(),
            base.maxDedup(),
            base.dedupTtl(),
            base.attempts(),
            base.initialBackoff(),
            base.maxClockSkew(),
            base.shutdownTimeout()
        );
        try (var broker = new InMemoryBroker();
            var a = MessagingRuntime.open(A, broker.endpoint("a"), one);
            var b = MessagingRuntime.open(B, broker.endpoint("b"), base)) {
            broker.partition("b", true);
            var first = a.request(B, request, "a", Duration.ofMillis(500));
            var second = a.request(B, request, "b", Duration.ofMillis(500));
            assertInstanceOf(
                RejectedExecutionException.class,
                assertThrows(
                    ExecutionException.class,
                    () -> second.toCompletableFuture().get(2, TimeUnit.SECONDS)
                )
                    .getCause()
            );
            assertThrows(
                ExecutionException.class,
                () -> first.toCompletableFuture().get(2, TimeUnit.SECONDS)
            );
            broker.partition("b", false);
            var entered = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            var sub = b.subscribe(
                event,
                (e, v) -> {
                    entered.countDown();
                    try {
                        release.await();
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                    }
                }
            );
            try {
                a.send(event, Optional.of(B), "x", Duration.ofSeconds(2))
                    .toCompletableFuture()
                    .get(2, TimeUnit.SECONDS);
                assertTrue(entered.await(2, TimeUnit.SECONDS));
                sub.close();
                assertFalse(sub.awaitIdle(Duration.ofMillis(10)));
            } finally {
                release.countDown();
                sub.close();
            }
            assertTrue(sub.awaitIdle(Duration.ofSeconds(2)));
        }
    }

    @Test
    void directedEventAndClose() throws Exception {
        try (var broker = new InMemoryBroker();
            var a = MessagingRuntime.open(A, broker.endpoint("a"), MessagingLimits.defaults());
            var b = MessagingRuntime.open(B, broker.endpoint("b"), MessagingLimits.defaults());
            var c = MessagingRuntime.open(
                C,
                broker.endpoint("c"),
                MessagingLimits.defaults()
            )) {
            AtomicInteger n = new AtomicInteger(), m = new AtomicInteger();
            try (var sb = b.subscribe(event, (e, v) -> n.incrementAndGet());
                var sc = c.subscribe(event, (e, v) -> m.incrementAndGet())) {
                a.send(event, Optional.of(B), "message", Duration.ofSeconds(2))
                    .toCompletableFuture()
                    .get(2, TimeUnit.SECONDS);
                Await.until(Duration.ofSeconds(2), () -> n.get() == 1);
                assertEquals(0, m.get());
                sb.close();
                assertTrue(sb.awaitIdle(Duration.ofSeconds(1)));
            }
        }
    }
}
