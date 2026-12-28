package me.blueslime.meteor.messaging.valkey.inbox;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.messaging.api.*;
import me.blueslime.meteor.messaging.codec.MessageCodec;
import me.blueslime.meteor.messaging.runtime.*;
import me.blueslime.meteor.messaging.valkey.streams.ValkeyStreamTransport;
import me.blueslime.meteor.serialization.api.DataValue;
import me.blueslime.meteor.valkey.client.ValkeyClient;
import org.junit.jupiter.api.Test;
import java.security.MessageDigest;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.*;

class ValkeyEventInboxTest {
    private static final NamespacedKey A = NamespacedKey.parse("test:a"),
        B = NamespacedKey.parse("test:b"),
        EVENT = NamespacedKey.parse("test:credits");
    private static final MessagingLimits LIMITS = MessagingLimits.defaults();

    private static ValkeyClient.Config config() {
        String port = System.getenv("METEOR_TEST_VALKEY_PORT");
        assumeTrue(port != null, "Dedicated Valkey required");
        return new ValkeyClient.Config(
            "127.0.0.1",
            Integer.parseInt(port),
            null,
            null,
            0,
            false,
            8,
            Duration.ofSeconds(2)
        );
    }

    private static void await(Callable<Boolean> condition) throws Exception {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        while (!condition.call()) {
            if (System.nanoTime() >= until) {
                fail("Condition not reached");
            }
            Thread.sleep(20);
        }
    }

    private static String digest(MessageEnvelope event) throws Exception {
        return HexFormat.of()
            .formatHex(
                MessageDigest.getInstance("SHA-256")
                    .digest(new MessageCodec(LIMITS.maxBytes()).encode(event))
            );
    }

    private static MessageEnvelope event(String payload) {
        return MessageEnvelope.event(
            A,
            Optional.of(B),
            EVENT,
            1,
            Instant.now(),
            Duration.ofSeconds(30),
            DataValue.string(payload)
        );
    }

    private static ValkeyStreamTransport.Settings streamSettings() {
        return new ValkeyStreamTransport.Settings(
            2,
            100,
            1_048_576,
            1,
            Duration.ofMinutes(15),
            Duration.ofMillis(100),
            Duration.ofMillis(50),
            Duration.ofSeconds(5),
            false
        );
    }

    private static MessagingRuntime receiver(
        ValkeyStreamTransport transport,
        ValkeyEventInbox inbox,
        java.util.function.Consumer<MessageEnvelope> body
    )
        throws Exception {
        return MessagingRuntime.openAdvanced(
            B,
            transport,
            LIMITS,
            Clock.systemUTC(),
            e -> e.sender().equals(A) && e.topic().equals(EVENT),
            Optional.of(new MessagingRuntime.InboxBinding(inbox, e -> e.topic().equals(EVENT))),
            e -> {},
            bus -> bus.subscribe(EVENT, 1, body)
        );
    }

    @Test
    void claimRenewCompleteAndExpiredOwnershipCannotWin() throws Exception {
        var cfg = config();
        var ns = "inbox-test:" + UUID.randomUUID();
        try (var client = ValkeyClient.connect(cfg)) {
            var inbox = new ValkeyEventInbox(
                client,
                ns,
                new ValkeyEventInbox.Settings(
                    Duration.ofMillis(150),
                    Duration.ofMinutes(12)
                )
            );
            var key = new EventInbox.Key(B, A, UUID.randomUUID());
            String digest = "a".repeat(64);
            var first = inbox.acquire(key, digest).lease().orElseThrow();
            assertEquals(EventInbox.Status.BUSY, inbox.acquire(key, digest).status());
            assertEquals(EventInbox.Status.CONFLICT, inbox.acquire(key, "b".repeat(64)).status());
            assertTrue(inbox.renew(first));
            assertTrue(inbox.complete(first));
            assertFalse(inbox.release(first));
            assertEquals(EventInbox.Status.COMPLETED, inbox.acquire(key, digest).status());
            var nextKey = new EventInbox.Key(B, A, UUID.randomUUID());
            var old = inbox.acquire(nextKey, digest).lease().orElseThrow();
            await(() -> client.execute(j -> j.get(inbox.key(nextKey))) == null);
            var replacement = inbox.acquire(nextKey, digest).lease().orElseThrow();
            assertFalse(inbox.complete(old));
            assertFalse(inbox.release(old));
            assertTrue(inbox.complete(replacement));
        }
    }

    @Test
    void persistentDedupAcrossRuntimeRestartAndConflict() throws Exception {
        var cfg = config();
        var ns = "inbox-test:" + UUID.randomUUID();
        try (var db = ValkeyClient.connect(cfg);
            var a = MessagingRuntime.open(
                A,
                ValkeyStreamTransport.connect(cfg, ns, A, streamSettings()),
                LIMITS
            )) {
            var inbox = new ValkeyEventInbox(db, ns, ValkeyEventInbox.Settings.defaults());
            var message = event("credits");
            var calls = new AtomicInteger();
            var first = ValkeyStreamTransport.connect(cfg, ns, B, streamSettings());
            try (var b = receiver(first, inbox, e -> calls.incrementAndGet())) {
                a.publish(message).toCompletableFuture().get(4, TimeUnit.SECONDS);
                await(() -> first.stats().acknowledged() == 1);
            }
            var next = ValkeyStreamTransport.connect(cfg, ns, B, streamSettings());
            try (var b = receiver(next, inbox, e -> calls.incrementAndGet())) {
                a.publish(message).toCompletableFuture().get(4, TimeUnit.SECONDS);
                var changed = new MessageEnvelope(
                    message.id(),
                    message.sender(),
                    message.target(),
                    message.topic(),
                    message.version(),
                    message.kind(),
                    message.correlation(),
                    message.createdAt(),
                    message.ttl(),
                    DataValue.string("different credits")
                );
                a.publish(changed).toCompletableFuture().get(4, TimeUnit.SECONDS);
                await(() -> next.stats().acknowledged() >= 2);
                assertEquals(1, calls.get());
                assertTrue(next.stats().discarded() >= 1);
            }
        }
    }

    @Test
    void busyClaimDefersWithoutPoisonBudgetThenRecoversAndRenews() throws Exception {
        var cfg = config();
        var ns = "inbox-test:" + UUID.randomUUID();
        try (var db = ValkeyClient.connect(cfg);
            var a = MessagingRuntime.open(
                A,
                ValkeyStreamTransport.connect(cfg, ns, A, streamSettings()),
                LIMITS
            )) {
            var inbox = new ValkeyEventInbox(
                db,
                ns,
                new ValkeyEventInbox.Settings(
                    Duration.ofMillis(400),
                    Duration.ofMinutes(12)
                )
            );
            var message = event("recover");
            var key = new EventInbox.Key(B, A, message.id());
            inbox.acquire(key, digest(message));
            var entered = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            var calls = new AtomicInteger();
            var bt = ValkeyStreamTransport.connect(cfg, ns, B, streamSettings());
            try (var b = receiver(
                bt,
                inbox,
                e -> {
                    calls.incrementAndGet();
                    entered.countDown();
                    try {
                        release.await();
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                    }
                }
            )) {
                try {
                    a.publish(message).toCompletableFuture().get(4, TimeUnit.SECONDS);
                    assertTrue(entered.await(5, TimeUnit.SECONDS));
                    Thread.sleep(
                        700
                    ); // more than one claim lease. Runtime renews while handler remains
                                       // active
                    assertEquals(
                        EventInbox.Status.BUSY,
                        inbox.acquire(key, digest(message)).status()
                    );
                    assertTrue(bt.stats().deferred() > 0);
                    assertEquals(0, bt.stats().deadLettered());
                } finally {
                    release.countDown();
                }
                await(() -> bt.stats().acknowledged() == 1);
                assertEquals(1, calls.get());
                assertEquals(
                    EventInbox.Status.COMPLETED,
                    inbox.acquire(key, digest(message)).status()
                );
            }
        }
    }
}
