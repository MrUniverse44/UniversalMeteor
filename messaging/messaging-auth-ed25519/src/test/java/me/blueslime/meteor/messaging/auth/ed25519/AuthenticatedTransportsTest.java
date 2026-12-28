package me.blueslime.meteor.messaging.auth.ed25519;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.messaging.api.*;
import me.blueslime.meteor.messaging.api.AcknowledgedMessageTransport.Disposition;
import me.blueslime.meteor.messaging.codec.MessageCodec;
import me.blueslime.meteor.serialization.api.DataValue;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class AuthenticatedTransportsTest {
    static final NamespacedKey A = NamespacedKey.parse("test:a"),
        B = NamespacedKey.parse("test:b"),
        C = NamespacedKey.parse("test:c");

    static KeyPair key() throws Exception {
        return KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
    }

    static final class BrokerEndpoint implements AcknowledgedMessageTransport {
        final NamespacedKey node;
        byte[] wire;
        DeliveryReceiver receiver;

        BrokerEndpoint(NamespacedKey node) {
            this.node = node;
        }

        @Override
        public Optional<NamespacedKey> recipient() {
            return Optional.of(node);
        }

        @Override
        public void startAcknowledged(DeliveryReceiver receiver) {
            this.receiver = receiver;
        }

        @Override
        public Receipt publish(byte[] wire) {
            this.wire = wire;
            return new Receipt(Publication.DURABLE_ACCEPTED, OptionalInt.empty());
        }

        @Override
        public void close() {}

        Disposition deliver(byte[] wire) throws Exception {
            return receiver.receive(wire).toCompletableFuture().get(3, TimeUnit.SECONDS);
        }
    }

    static MessageEnvelope event(NamespacedKey sender) {
        return MessageEnvelope.event(
            sender,
            Optional.of(B),
            NamespacedKey.parse("test:event"),
            1,
            Instant.now(),
            Duration.ofSeconds(3),
            DataValue.string("hello")
        );
    }

    static byte[] forged(Ed25519Keys signer, byte[] body) {
        var encoder = Base64.getUrlEncoder().withoutPadding();
        return ("M2."
            + encoder.encodeToString(body)
            + "."
            + encoder.encodeToString(signer.sign(body)))
            .getBytes(StandardCharsets.US_ASCII);
    }

    @Test
    void tamperImpersonationUnsignedRejectionAndProcessingAck() throws Exception {
        var aKey = key();
        var bKey = key();
        var cKey = key();
        var trust = Map.of(A, List.of(aKey.getPublic()), B, List.of(bKey.getPublic()));
        var aKeys = new Ed25519Keys("test-realm", A, aKey.getPrivate(), trust);
        var bKeys = new Ed25519Keys("test-realm", B, bKey.getPrivate(), trust);
        var cKeys = new Ed25519Keys(
            "test-realm",
            C,
            cKey.getPrivate(),
            Map.of(C, List.of(cKey.getPublic()))
        );
        var source = new BrokerEndpoint(A);
        var target = new BrokerEndpoint(B);
        var codec = new MessageCodec(4096);
        var received = new AtomicReference<MessageEnvelope>();
        try (var sender = AuthenticatedTransports.wrap(
            source,
            aKeys,
            AuthenticatedTransports.Limits.defaults()
        );
            var receiver = AuthenticatedTransports.wrap(
                target,
                bKeys,
                AuthenticatedTransports.Limits.defaults()
            )) {
            assertInstanceOf(AcknowledgedMessageTransport.class, receiver);
            var release = new CompletableFuture<Disposition>();
            var admitted = new CountDownLatch(1);
            ((AcknowledgedMessageTransport) receiver)
                .startAcknowledged(
                    body -> {
                        received.set(codec.decode(body));
                        admitted.countDown();
                        return release;
                    }
                );
            var e = event(A);
            var raw = codec.encode(e);
            sender.publish(e, raw);
            var outcome = target.receiver.receive(source.wire).toCompletableFuture();
            assertTrue(admitted.await(2, TimeUnit.SECONDS));
            assertEquals(e, received.get());
            assertFalse(outcome.isDone());
            release.complete(Disposition.ACK);
            assertEquals(Disposition.ACK, outcome.get(2, TimeUnit.SECONDS));
            byte[] modified = source.wire.clone();
            modified[15] = modified[15] == 'A' ? (byte) 'B' : (byte) 'A';
            assertEquals(Disposition.DISCARD, target.deliver(modified));
            assertEquals(Disposition.DISCARD, target.deliver(raw));
            assertEquals(
                Disposition.DISCARD,
                target.deliver(forged(aKeys, codec.encode(event(B))))
            );
            assertEquals(
                Disposition.DISCARD,
                target.deliver(forged(cKeys, codec.encode(event(C))))
            );
            assertThrows(
                SecurityException.class,
                () -> sender.publish(event(B), codec.encode(event(B)))
            );
            var wrongRealm = new Ed25519Keys("other-realm", A, aKey.getPrivate(), trust);
            assertEquals(Disposition.DISCARD, target.deliver(forged(wrongRealm, raw)));
            assertEquals(5, AuthenticatedTransports.stats(receiver).orElseThrow().invalid());
            assertThrows(
                IllegalArgumentException.class,
                () -> new Ed25519Keys(
                    "test-realm",
                    A,
                    aKey.getPrivate(),
                    Map.of(
                        A,
                        List.of(aKey.getPublic()),
                        B,
                        List.of(aKey.getPublic())
                    )
                )
            );
        }
    }

    @Test
    void pinnedRotationAndWrongPrivateKeyRejection() throws Exception {
        var old = key();
        var next = key();
        var b = key();
        var codec = new MessageCodec(4096);
        var overlap = Map.of(A, List.of(old.getPublic(), next.getPublic()), B, List.of(b.getPublic()));
        var revoked = Map.of(A, List.of(next.getPublic()), B, List.of(b.getPublic()));
        var oldKeys = new Ed25519Keys("test-realm", A, old.getPrivate(), overlap);
        var nextKeys = new Ed25519Keys("test-realm", A, next.getPrivate(), overlap);
        assertThrows(
            IllegalArgumentException.class,
            () -> new Ed25519Keys("test-realm", A, b.getPrivate(), overlap)
        );
        var body = codec.encode(event(A));
        for (var trust : List.of(overlap, revoked)) {
            var endpoint = new BrokerEndpoint(B);
            try (var transport = AuthenticatedTransports.wrap(
                endpoint,
                new Ed25519Keys("test-realm", B, b.getPrivate(), trust),
                AuthenticatedTransports.Limits.defaults()
            )) {
                ((AcknowledgedMessageTransport) transport)
                    .startAcknowledged(
                        wire -> CompletableFuture.completedFuture(Disposition.ACK)
                    );
                assertEquals(
                    trust == overlap ? Disposition.ACK : Disposition.DISCARD,
                    endpoint.deliver(forged(oldKeys, body))
                );
                assertEquals(Disposition.ACK, endpoint.deliver(forged(nextKeys, body)));
            }
        }
    }
}
