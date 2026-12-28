package me.blueslime.meteor.messaging.rabbitmq;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.*;
import me.blueslime.meteor.messaging.api.*;
import me.blueslime.meteor.messaging.runtime.*;
import me.blueslime.meteor.serialization.api.Codecs;
import me.blueslime.meteor.core.api.NamespacedKey;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;

class RabbitMessagingTest {
    @Test
    void actualFanoutConfirmAndReply() throws Exception {
        String uri = System.getenv("METEOR_TEST_RABBITMQ_URI");
        assumeTrue(uri != null, "Dedicated RabbitMQ fixture required");
        var namespace = "meteor-fixture-" + UUID.randomUUID();
        var aId = NamespacedKey.parse("test:a");
        var bId = NamespacedKey.parse("test:b");
        var topic = new RequestTopic<>(
            NamespacedKey.parse("test:echo"),
            1,
            Codecs.STRING,
            Codecs.STRING
        );
        var event = new MessageTopic<>(NamespacedKey.parse("test:event"), 1, Codecs.STRING);
        try (var a = MessagingRuntime.open(
            aId,
            new RabbitMqTransport(uri, namespace, Duration.ofSeconds(5)),
            MessagingLimits.defaults()
        );
            var b = MessagingRuntime.open(
                bId,
                new RabbitMqTransport(uri, namespace, Duration.ofSeconds(5)),
                MessagingLimits.defaults()
            );
            var responder = b.respond(topic, (e, s) -> s + "!")) {
            assertEquals(
                MessageTransport.Publication.BROKER_CONFIRMED,
                a.send(event, Optional.empty(), "event", Duration.ofSeconds(2))
                    .toCompletableFuture()
                    .get(5, TimeUnit.SECONDS)
                    .publication()
            );
            assertEquals(
                "hello!",
                a.request(bId, topic, "hello", Duration.ofSeconds(4))
                    .toCompletableFuture()
                    .get(6, TimeUnit.SECONDS)
            );
        }
    }
}
