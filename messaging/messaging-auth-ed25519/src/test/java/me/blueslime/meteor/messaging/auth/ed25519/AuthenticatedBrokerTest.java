package me.blueslime.meteor.messaging.auth.ed25519;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.messaging.api.*;
import me.blueslime.meteor.messaging.runtime.*;
import me.blueslime.meteor.messaging.rabbitmq.durable.RabbitMqDurableTransport;
import me.blueslime.meteor.messaging.valkey.streams.ValkeyStreamTransport;
import me.blueslime.meteor.serialization.api.Codecs;
import me.blueslime.meteor.valkey.client.ValkeyClient;
import org.junit.jupiter.api.Test;

import java.security.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.*;

class AuthenticatedBrokerTest {
    static final NamespacedKey A = NamespacedKey.parse("test:a"), B = NamespacedKey.parse("test:b");
    static final MessageTopic<String> EVENT = new MessageTopic<>(NamespacedKey.parse("test:event"), 1, Codecs.STRING);
    static final RequestTopic<String, String> ECHO = new RequestTopic<>(
        NamespacedKey.parse("test:echo"),
        1,
        Codecs.STRING,
        Codecs.STRING
    );

    @FunctionalInterface
    interface Transport {
        MessageTransport create(NamespacedKey node) throws Exception;
    }

    private void live(Transport factory) throws Exception {
        var gen = KeyPairGenerator.getInstance("Ed25519");
        var aKey = gen.generateKeyPair();
        var bKey = gen.generateKeyPair();
        var trust = Map.of(A, List.of(aKey.getPublic()), B, List.of(bKey.getPublic()));
        var attempts = new AtomicInteger();
        var success = new CountDownLatch(1);
        var at = AuthenticatedTransports.wrap(
            factory.create(A),
            new Ed25519Keys("test-realm", A, aKey.getPrivate(), trust),
            AuthenticatedTransports.Limits.defaults()
        );
        var bt = AuthenticatedTransports.wrap(
            factory.create(B),
            new Ed25519Keys("test-realm", B, bKey.getPrivate(), trust),
            AuthenticatedTransports.Limits.defaults()
        );
        try (var a = MessagingRuntime.open(A, at, MessagingLimits.defaults());
            var b = MessagingRuntime.openConfigured(
                B,
                bt,
                MessagingLimits.defaults(),
                bus -> {
                    bus.subscribe(
                        EVENT,
                        (m, v) -> {
                            if (attempts.incrementAndGet() == 1) {
                                throw new IllegalStateException(
                                    "retry authenticated wire"
                                );
                            }
                            success.countDown();
                        }
                    );
                    bus.respond(ECHO, (m, v) -> v + "!");
                }
            )) {
            assertEquals(
                "hello!",
                a.request(B, ECHO, "hello", Duration.ofSeconds(4))
                    .toCompletableFuture()
                    .get(5, TimeUnit.SECONDS)
            );
            a.send(EVENT, Optional.of(B), "retry", Duration.ofSeconds(10))
                .toCompletableFuture()
                .get(5, TimeUnit.SECONDS);
            assertTrue(success.await(8, TimeUnit.SECONDS));
            assertEquals(2, attempts.get());
            assertTrue(AuthenticatedTransports.stats(bt).orElseThrow().verified() >= 3);
        }
    }

    @Test
    void actualSignedRabbitMqReplyAndRetry() throws Exception {
        var uri = System.getenv("METEOR_TEST_RABBITMQ_URI");
        assumeTrue(uri != null, "Dedicated RabbitMQ fixture required");
        var ns = "meteor-auth-rabbit-" + UUID.randomUUID();
        var settings = new RabbitMqDurableTransport.Settings(
            8,
            100,
            16 * 1024 * 1024,
            1_048_576,
            3,
            Duration.ofMillis(50),
            Duration.ofSeconds(5),
            Duration.ofSeconds(5),
            true,
            Set.of()
        );
        live(node -> new RabbitMqDurableTransport(uri, ns, node, settings));
    }

    @Test
    void actualSignedStreamReplyAndRetry() throws Exception {
        var port = System.getenv("METEOR_TEST_VALKEY_PORT");
        assumeTrue(port != null, "Dedicated Valkey fixture required");
        var ns = "meteor-auth-valkey:" + UUID.randomUUID();
        var config = new ValkeyClient.Config(
            "127.0.0.1",
            Integer.parseInt(port),
            null,
            null,
            0,
            false,
            4,
            Duration.ofSeconds(2)
        );
        var settings = new ValkeyStreamTransport.Settings(
            8,
            100,
            1_048_576,
            3,
            Duration.ofMinutes(15),
            Duration.ofMillis(250),
            Duration.ofMillis(50),
            Duration.ofSeconds(5),
            false
        );
        live(node -> ValkeyStreamTransport.connect(config, ns, node, settings));
    }
}
