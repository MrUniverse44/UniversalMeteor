package me.blueslime.meteor.messaging.rabbitmq.durable;

import com.rabbitmq.client.ConnectionFactory;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.messaging.api.*;
import me.blueslime.meteor.messaging.runtime.*;
import me.blueslime.meteor.serialization.api.Codecs;
import org.junit.jupiter.api.Test;

import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.*;

class RabbitMqDurableTransportTest {
    private static final NamespacedKey A = NamespacedKey.parse("test:a"),
        B = NamespacedKey.parse("test:b"),
        C = NamespacedKey.parse("test:c");
    private static final MessageTopic<String> EVENT = new MessageTopic<>(
        NamespacedKey.parse("test:event"),
        1,
        Codecs.STRING
    );
    private static final RequestTopic<String, String> REQUEST = new RequestTopic<>(
        NamespacedKey.parse("test:echo"),
        1,
        Codecs.STRING,
        Codecs.STRING
    );
    private static final MessagingLimits LIMITS = MessagingLimits.defaults();

    private static String uri() {
        String uri = System.getenv("METEOR_TEST_RABBITMQ_URI");
        assumeTrue(uri != null, "Dedicated RabbitMQ fixture required");
        return uri;
    }

    private static RabbitMqDurableTransport.Settings settings(
        int attempts,
        boolean all,
        Set<NamespacedKey> topics
    ) {
        return new RabbitMqDurableTransport.Settings(
            4,
            100,
            16 * 1024 * 1024,
            1_048_576,
            attempts,
            Duration.ofMillis(50),
            Duration.ofSeconds(5),
            Duration.ofSeconds(5),
            all,
            topics
        );
    }

    private static void await(Callable<Boolean> condition) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        while (!condition.call()) {
            if (System.nanoTime() >= deadline) {
                fail("Condition not reached before timeout");
            }
            Thread.sleep(20);
        }
    }

    private static void send(MessagingRuntime bus, Optional<NamespacedKey> target, String text)
        throws Exception {
        assertEquals(
            MessageTransport.Publication.DURABLE_ACCEPTED,
            bus.send(EVENT, target, text, Duration.ofMinutes(1))
                .toCompletableFuture()
                .get(5, TimeUnit.SECONDS)
                .publication()
        );
    }

    @Test
    void provisionedOfflineQueueAndAckAfterHandlerWithCorrelatedReply() throws Exception {
        var uri = uri();
        var ns = "meteor-rabbit-test-" + UUID.randomUUID();
        var at = new RabbitMqDurableTransport(uri, ns, A, settings(3, true, Set.of()));
        var old = new RabbitMqDurableTransport(uri, ns, B, settings(3, true, Set.of()));
        try (var a = MessagingRuntime.open(A, at, LIMITS)) {
            try (var b = MessagingRuntime.open(B, old, LIMITS)) {
                /* provision durable node queue */
            }
            send(a, Optional.of(B), "offline");
            assertThrows(ExecutionException.class, () -> send(a, Optional.of(C), "unprovisioned"));
            var bt = new RabbitMqDurableTransport(uri, ns, B, settings(3, true, Set.of()));
            var entered = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            var calls = new AtomicInteger();
            try (var b = MessagingRuntime.openConfigured(
                B,
                bt,
                LIMITS,
                bus -> {
                    bus.subscribe(
                        EVENT,
                        (m, v) -> {
                            assertEquals("offline", v);
                            calls.incrementAndGet();
                            entered.countDown();
                            try {
                                release.await();
                            } catch (InterruptedException ex) {
                                Thread.currentThread().interrupt();
                            }
                        }
                    );
                    bus.respond(REQUEST, (m, v) -> v + "!");
                }
            )) {
                try {
                    assertTrue(entered.await(5, TimeUnit.SECONDS));
                    assertEquals(0, bt.stats().acknowledged());
                } finally {
                    release.countDown();
                }
                await(() -> bt.stats().acknowledged() == 1);
                assertEquals(1, calls.get());
                assertEquals(
                    "hello!",
                    a.request(B, REQUEST, "hello", Duration.ofSeconds(4))
                        .toCompletableFuture()
                        .get(5, TimeUnit.SECONDS)
                );
            }
        }
    }

    @Test
    void retryIsDirectedAndPoisonDeadLettered() throws Exception {
        var uri = uri();
        var ns = "meteor-rabbit-test-" + UUID.randomUUID();
        var at = new RabbitMqDurableTransport(uri, ns, A, settings(2, true, Set.of()));
        var bt = new RabbitMqDurableTransport(uri, ns, B, settings(2, true, Set.of()));
        var ct = new RabbitMqDurableTransport(uri, ns, C, settings(2, true, Set.of()));
        var calls = new AtomicInteger();
        var unrelated = new AtomicInteger();
        try (var a = MessagingRuntime.open(A, at, LIMITS);
            var b = MessagingRuntime.openConfigured(
                B,
                bt,
                LIMITS,
                bus -> bus.subscribe(
                    EVENT,
                    (m, v) -> {
                        calls.incrementAndGet();
                        throw new IllegalStateException("forced");
                    }
                )
            );
            var c = MessagingRuntime.openConfigured(
                C,
                ct,
                LIMITS,
                bus -> bus.subscribe(
                    EVENT,
                    (m, v) -> unrelated.incrementAndGet()
                )
            )) {
            send(a, Optional.empty(), "broadcast");
            await(() -> bt.stats().deadLettered() == 1 && ct.stats().acknowledged() == 1);
            assertEquals(2, calls.get());
            assertEquals(1, unrelated.get());
            assertEquals(1, bt.stats().retried());
            var factory = new ConnectionFactory();
            factory.setUri(uri);
            try (var connection = factory.newConnection();
                var channel = connection.createChannel()) {
                var dead = channel.basicGet(bt.deadLetterQueue(), true);
                assertNotNull(dead);
                assertEquals(
                    2,
                    ((Number) dead.getProps().getHeaders().get("meteor-attempt")).intValue()
                );
                assertNull(channel.basicGet(bt.deadLetterQueue(), true));
            }
        }
    }

    @Test
    void nativeTopicBindingAndDirectedBypass() throws Exception {
        var uri = uri();
        var ns = "meteor-rabbit-test-" + UUID.randomUUID();
        var at = new RabbitMqDurableTransport(uri, ns, A, settings(3, true, Set.of()));
        var bt = new RabbitMqDurableTransport(uri, ns, B, settings(3, false, Set.of(EVENT.key())));
        var ct = new RabbitMqDurableTransport(uri, ns, C, settings(3, false, Set.of()));
        var bCount = new AtomicInteger();
        var cCount = new AtomicInteger();
        try (var a = MessagingRuntime.open(A, at, LIMITS);
            var b = MessagingRuntime.openConfigured(
                B,
                bt,
                LIMITS,
                bus -> bus.subscribe(EVENT, (m, v) -> bCount.incrementAndGet())
            );
            var c = MessagingRuntime.openConfigured(
                C,
                ct,
                LIMITS,
                bus -> bus.subscribe(EVENT, (m, v) -> cCount.incrementAndGet())
            )) {
            var envelope = MessageEnvelope.event(
                A,
                Optional.empty(),
                EVENT.key(),
                1,
                Instant.now(),
                Duration.ofMinutes(1),
                Codecs.STRING.encode("duplicate")
            );
            a.publish(envelope).toCompletableFuture().get(5, TimeUnit.SECONDS);
            a.publish(envelope).toCompletableFuture().get(5, TimeUnit.SECONDS);
            await(() -> bt.stats().acknowledged() >= 2);
            assertEquals(1, bCount.get());
            assertEquals(0, ct.stats().delivered());
            send(a, Optional.of(C), "direct");
            await(() -> ct.stats().acknowledged() == 1);
            assertEquals(1, cCount.get());
        }
    }

    @Test
    void temporaryDeferralDoesNotExhaustPoisonRetryBudget() throws Exception {
        var uri = uri();
        var ns = "meteor-rabbit-defer-" + UUID.randomUUID();
        var at = new RabbitMqDurableTransport(uri, ns, A, settings(1, true, Set.of()));
        var bt = new RabbitMqDurableTransport(uri, ns, B, settings(1, true, Set.of()));
        var deliveries = new AtomicInteger();
        try (var a = MessagingRuntime.open(A, at, LIMITS);
            bt) {
            bt.startAcknowledged(
                wire -> CompletableFuture.completedFuture(
                    deliveries.incrementAndGet() <= 3
                        ? AcknowledgedMessageTransport.Disposition.DEFER
                        : AcknowledgedMessageTransport.Disposition.ACK
                )
            );
            send(a, Optional.of(B), "deferred");
            await(() -> bt.stats().acknowledged() == 1);
            assertEquals(4, deliveries.get());
            assertEquals(3, bt.stats().deferred());
            assertEquals(0, bt.stats().deadLettered());
        }
    }
}
