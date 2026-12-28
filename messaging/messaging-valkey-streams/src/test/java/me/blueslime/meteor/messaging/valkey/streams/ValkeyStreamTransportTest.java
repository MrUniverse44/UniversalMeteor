package me.blueslime.meteor.messaging.valkey.streams;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.messaging.api.*;
import me.blueslime.meteor.messaging.codec.MessageCodec;
import me.blueslime.meteor.messaging.runtime.*;
import me.blueslime.meteor.serialization.api.Codecs;
import me.blueslime.meteor.valkey.client.ValkeyClient;
import org.junit.jupiter.api.Test;

import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.*;

class ValkeyStreamTransportTest {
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

    private static ValkeyClient.Config config() {
        String port = System.getenv("METEOR_TEST_VALKEY_PORT");
        assumeTrue(port != null, "Dedicated Valkey fixture required");
        return new ValkeyClient.Config(
            "127.0.0.1",
            Integer.parseInt(port),
            null,
            null,
            0,
            false,
            4,
            Duration.ofSeconds(2)
        );
    }

    private static ValkeyStreamTransport.Settings settings(int attempts, int maxEntries) {
        return new ValkeyStreamTransport.Settings(
            2,
            maxEntries,
            1_048_576,
            attempts,
            Duration.ofMinutes(15),
            Duration.ofMillis(250),
            Duration.ofMillis(50),
            Duration.ofSeconds(5),
            false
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

    private static void send(MessagingRuntime bus, NamespacedKey target, String text)
        throws Exception {
        assertEquals(
            MessageTransport.Publication.DURABLE_ACCEPTED,
            bus.send(EVENT, Optional.of(target), text, Duration.ofMinutes(1))
                .toCompletableFuture()
                .get(5, TimeUnit.SECONDS)
                .publication()
        );
    }

    @Test
    void directedOfflineReplayAndProcessingAck() throws Exception {
        var config = config();
        String namespace = "meteor-stream-test:" + UUID.randomUUID();
        var at = ValkeyStreamTransport.connect(config, namespace, A, settings(3, 100));
        try (var inspector = ValkeyClient.connect(config);
            var a = MessagingRuntime.open(A, at, LIMITS)) {
            send(a, B, "offline"); // No target consumer/group exists yet.
            var bt = ValkeyStreamTransport.connect(config, namespace, B, settings(3, 100));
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
                    assertEquals(
                        1L,
                        inspector
                            .execute(
                                j -> j.xpending(
                                    bt.directedStream(),
                                    bt.consumerGroup()
                                )
                                    .getTotal()
                            )
                            .longValue()
                    );
                    assertEquals(0, bt.stats().acknowledged());
                } finally {
                    release.countDown();
                }
                await(() -> bt.stats().acknowledged() == 1);
                assertEquals(
                    0L,
                    inspector
                        .execute(
                            j -> j.xpending(bt.directedStream(), bt.consumerGroup())
                                .getTotal()
                        )
                        .longValue()
                );
                assertEquals(1, calls.get());
                assertEquals(
                    "hello!",
                    a.request(B, REQUEST, "hello", Duration.ofSeconds(5))
                        .toCompletableFuture()
                        .get(6, TimeUnit.SECONDS)
                );
            }
        }
    }

    @Test
    void retryDeadLetterAndBoundedOverload() throws Exception {
        var config = config();
        String namespace = "meteor-stream-test:" + UUID.randomUUID();
        var at = ValkeyStreamTransport.connect(config, namespace, A, settings(2, 20));
        var bt = ValkeyStreamTransport.connect(config, namespace, B, settings(2, 20));
        var calls = new AtomicInteger();
        try (var inspector = ValkeyClient.connect(config);
            var a = MessagingRuntime.open(A, at, LIMITS);
            var b = MessagingRuntime.openConfigured(
                B,
                bt,
                LIMITS,
                bus -> bus.subscribe(
                    EVENT,
                    (m, v) -> {
                        calls.incrementAndGet();
                        throw new IllegalStateException(
                            "forced business failure"
                        );
                    }
                )
            )) {
            send(a, B, "fail");
            await(() -> bt.stats().deadLettered() == 1);
            assertEquals(2, calls.get());
            assertEquals(2, bt.stats().retried());
            assertEquals(1L, inspector.execute(j -> j.xlen(bt.deadLetterStream())).longValue());
            assertEquals(
                0L,
                inspector
                    .execute(
                        j -> j.xpending(bt.directedStream(), bt.consumerGroup())
                            .getTotal()
                    )
                    .longValue()
            );
        }
        String bounded = "meteor-stream-test:" + UUID.randomUUID();
        var boundedTransport = ValkeyStreamTransport.connect(config, bounded, A, settings(2, 2));
        try (var a = MessagingRuntime.open(A, boundedTransport, LIMITS)) {
            send(a, C, "one");
            send(a, C, "two");
            assertThrows(ExecutionException.class, () -> send(a, C, "three"));
        }
    }

    @Test
    void recoverUnacknowledgedFromRetiredConsumerAndIgnoreWrongTarget() throws Exception {
        var config = config();
        String namespace = "meteor-stream-test:" + UUID.randomUUID();
        var at = ValkeyStreamTransport.connect(config, namespace, A, settings(3, 100));
        var old = ValkeyStreamTransport.connect(config, namespace, B, settings(3, 100));
        var admitted = new CountDownLatch(1);
        try (var a = MessagingRuntime.open(A, at, LIMITS);
            var inspector = ValkeyClient.connect(config)) {
            // Simulate consumer loss after admission, without falsely ACKing the unfinished task.
            old.startAcknowledged(
                wire -> {
                    admitted.countDown();
                    return new CompletableFuture<>();
                }
            );
            send(a, B, "recover");
            assertTrue(admitted.await(5, TimeUnit.SECONDS));
            old.close();
            assertEquals(
                1L,
                inspector
                    .execute(
                        j -> j.xpending(old.directedStream(), old.consumerGroup())
                            .getTotal()
                    )
                    .longValue()
            );
            var next = ValkeyStreamTransport.connect(config, namespace, B, settings(3, 100));
            var values = new LinkedBlockingQueue<String>();
            try (var b = MessagingRuntime.openConfigured(
                B,
                next,
                LIMITS,
                bus -> bus.subscribe(EVENT, (m, v) -> values.add(v))
            )) {
                assertEquals("recover", values.poll(5, TimeUnit.SECONDS));
                await(() -> next.stats().acknowledged() == 1);
                assertEquals(
                    0L,
                    inspector
                        .execute(
                            j -> j.xpending(
                                next.directedStream(),
                                next.consumerGroup()
                            )
                                .getTotal()
                        )
                        .longValue()
                );
                // Directed traffic to another node isn't read by this consumer at all.
                send(a, C, "unrelated");
                assertNull(values.poll(500, TimeUnit.MILLISECONDS));
                assertEquals(1, next.stats().delivered());
            }
        } finally {
            old.close();
        }
    }

    @Test
    void durableBroadcastGroupsAndDuplicateIds() throws Exception {
        var config = config();
        String namespace = "meteor-stream-test:" + UUID.randomUUID();
        var at = ValkeyStreamTransport.connect(config, namespace, A, settings(3, 100));
        var bt = ValkeyStreamTransport.connect(config, namespace, B, settings(3, 100));
        var ct = ValkeyStreamTransport.connect(config, namespace, C, settings(3, 100));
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
            await(() -> bt.stats().acknowledged() == 2 && ct.stats().acknowledged() == 2);
            assertEquals(1, bCount.get());
            assertEquals(1, cCount.get());
        }
    }

    @Test
    void offlineReplayRefusesActiveConsumerAndRetainsOriginalWire() throws Exception {
        var config = config();
        String namespace = "meteor-stream-replay:" + UUID.randomUUID();
        var at = ValkeyStreamTransport.connect(config, namespace, A, settings(3, 100));
        var bt = ValkeyStreamTransport.connect(config, namespace, B, settings(3, 100));
        var calls = new AtomicInteger();
        try (var inspector = ValkeyClient.connect(config);
            var a = MessagingRuntime.open(A, at, LIMITS)) {
            var admin = new ValkeyStreamsAdmin(inspector, namespace);
            try (var b = MessagingRuntime.openConfigured(
                B,
                bt,
                LIMITS,
                bus -> bus.subscribe(EVENT, (m, v) -> calls.incrementAndGet())
            )) {
                send(a, B, "replay");
                await(() -> bt.stats().acknowledged() == 1);
                assertEquals(1, admin.backlog(bt.directedStream(), bt.consumerGroup()).retained());
                assertEquals(0, admin.backlog(bt.directedStream(), bt.consumerGroup()).pending());
                assertThrows(
                    RuntimeException.class,
                    () -> admin.rewindOffline(bt.directedStream(), bt.consumerGroup(), "0-0")
                );
            }
            assertEquals(1, admin.read(bt.directedStream(), "-", "+", 10).size());
            admin.rewindOffline(bt.directedStream(), bt.consumerGroup(), "0-0");
            var next = ValkeyStreamTransport.connect(config, namespace, B, settings(3, 100));
            try (var b = MessagingRuntime.openConfigured(
                B,
                next,
                LIMITS,
                bus -> bus.subscribe(EVENT, (m, v) -> calls.incrementAndGet())
            )) {
                await(() -> next.stats().acknowledged() == 1);
                assertEquals(2, calls.get());
            }
        }
    }

    @Test
    void actualBoundedBurstDrainsAllMessages() throws Exception {
        var config = config();
        String namespace = "meteor-stream-load:" + UUID.randomUUID();
        var s = new ValkeyStreamTransport.Settings(
            32,
            1024,
            1_048_576,
            3,
            Duration.ofMinutes(15),
            Duration.ofMillis(250),
            Duration.ofMillis(50),
            Duration.ofSeconds(5),
            false
        );
        var at = ValkeyStreamTransport.connect(config, namespace, A, s);
        var bt = ValkeyStreamTransport.connect(config, namespace, B, s);
        var received = new AtomicInteger();
        long start = System.nanoTime();
        try (var a = MessagingRuntime.open(A, at, LIMITS);
            var b = MessagingRuntime.openConfigured(
                B,
                bt,
                LIMITS,
                bus -> bus.subscribe(
                    EVENT,
                    (m, v) -> received.incrementAndGet()
                )
            )) {
            for (int batch = 0; batch < 8; batch++) {
                var pending = new ArrayList<CompletableFuture<?>>();
                for (int i = 0; i < 32; i++) {
                    pending.add(
                        a.send(
                            EVENT,
                            Optional.of(B),
                            "burst-" + batch + "-" + i,
                            Duration.ofSeconds(20)
                        )
                            .toCompletableFuture()
                    );
                }
                CompletableFuture.allOf(pending.toArray(CompletableFuture[]::new))
                    .get(5, TimeUnit.SECONDS);
            }
            await(() -> bt.stats().acknowledged() == 256);
            assertEquals(256, received.get());
            assertEquals(0, bt.stats().deadLettered());
            System.out.println(
                "256 retained directed messages drained in "
                    + Duration.ofNanos(System.nanoTime() - start).toMillis()
                    + " ms (fixture, not production benchmark)"
            );
        }
    }
}
