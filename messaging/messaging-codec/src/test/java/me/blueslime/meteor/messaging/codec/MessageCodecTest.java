package me.blueslime.meteor.messaging.codec;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import me.blueslime.meteor.messaging.api.MessageEnvelope;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.serialization.api.DataValue;
import java.time.*;
import java.util.*;

class MessageCodecTest {
    @Test
    void roundtripAndUtf8() {
        var e = MessageEnvelope.event(
            NamespacedKey.parse("test:sender"),
            Optional.empty(),
            NamespacedKey.parse("test:event"),
            2,
            Instant.now(),
            Duration.ofSeconds(3),
            DataValue.object(Map.of("text", DataValue.string("hola 🌍")))
        );
        var c = new MessageCodec(1024);
        assertEquals(e, c.decode(c.encode(e)));
        assertThrows(IllegalArgumentException.class, () -> c.decode(new byte[] { (byte) 0xff }));
        assertThrows(IllegalArgumentException.class, () -> c.decode(new byte[1025]));
    }

    @Test
    void unknownWireAndExtraKeys() {
        var c = new MessageCodec(1024);
        assertThrows(
            RuntimeException.class,
            () -> c.decode("{\"wire\":9}".getBytes(java.nio.charset.StandardCharsets.UTF_8))
        );
        var e = MessageEnvelope.request(
            NamespacedKey.parse("test:a"),
            NamespacedKey.parse("test:b"),
            NamespacedKey.parse("test:rq"),
            1,
            Instant.now(),
            Duration.ofSeconds(1),
            DataValue.nil()
        );
        assertThrows(
            IllegalStateException.class,
            () -> e.reply(
                NamespacedKey.parse("test:c"),
                Instant.now(),
                DataValue.nil(),
                false
            )
        );
    }
}
