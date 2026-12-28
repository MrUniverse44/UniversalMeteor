package me.blueslime.meteor.messaging.valkey;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.*;
import me.blueslime.meteor.messaging.api.*;
import me.blueslime.meteor.messaging.runtime.*;
import me.blueslime.meteor.valkey.client.ValkeyClient;
import me.blueslime.meteor.serialization.api.Codecs;
import me.blueslime.meteor.core.api.NamespacedKey;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

class ValkeyMessagingTest {
    @Test
    void actualPubSubRequestReply() throws Exception {
        String port = System.getenv("METEOR_TEST_VALKEY_PORT");
        assumeTrue(port != null, "Dedicated Valkey fixture required");
        var config = new ValkeyClient.Config(
            "127.0.0.1",
            Integer.parseInt(port),
            null,
            null,
            0,
            false,
            4,
            Duration.ofSeconds(3)
        );
        var namespace = "meteor-fixture:" + UUID.randomUUID();
        var aId = NamespacedKey.parse("test:a");
        var bId = NamespacedKey.parse("test:b");
        var topic = new RequestTopic<>(
            NamespacedKey.parse("test:echo"),
            1,
            Codecs.STRING,
            Codecs.STRING
        );
        try (var a = MessagingRuntime.open(
            aId,
            ValkeyTransport.connect(config, namespace, Duration.ofSeconds(5)),
            MessagingLimits.defaults()
        );
            var b = MessagingRuntime.open(
                bId,
                ValkeyTransport.connect(config, namespace, Duration.ofSeconds(5)),
                MessagingLimits.defaults()
            );
            var responder = b.respond(topic, (e, s) -> s + "!")) {
            assertEquals(
                "hello!",
                a.request(bId, topic, "hello", Duration.ofSeconds(3))
                    .toCompletableFuture()
                    .get(5, TimeUnit.SECONDS)
            );
        }
    }
}
