package me.blueslime.meteor.messaging.codec;

import me.blueslime.meteor.messaging.api.MessageEnvelope;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.serialization.api.*;
import me.blueslime.meteor.serialization.json.JsonFormat;
import java.nio.*;
import java.nio.charset.*;
import java.time.*;
import java.util.*;

/** Strict UTF-8 JSON wire format, with independent byte and structure limits. */
public final class MessageCodec {
    public static final int WIRE_VERSION = 1;
    private static final Set<String> KEYS = Set.of(
        "wire",
        "id",
        "sender",
        "target",
        "topic",
        "version",
        "kind",
        "correlation",
        "created",
        "ttl",
        "payload"
    );
    private final int maxBytes;
    private final JsonFormat format;

    public MessageCodec(int maxBytes) {
        if (maxBytes < 256 || maxBytes > 8 * 1024 * 1024) {
            throw new IllegalArgumentException("Wire size limit");
        }
        this.maxBytes = maxBytes;
        format = new JsonFormat(
            new SerializationLimits(maxBytes, 48, 100_000, Math.min(maxBytes, 262_144)),
            false
        );
    }

    public int maxBytes() {
        return maxBytes;
    }

    public byte[] encode(MessageEnvelope e) {
        var obj = new LinkedHashMap<String, DataValue>();
        obj.put("wire", DataValue.number(WIRE_VERSION));
        obj.put("id", DataValue.string(e.id().toString()));
        obj.put("sender", DataValue.string(e.sender().toString()));
        obj.put(
            "target",
            e.target()
                .<DataValue>map(k -> DataValue.string(k.toString()))
                .orElse(DataValue.nil())
        );
        obj.put("topic", DataValue.string(e.topic().toString()));
        obj.put("version", DataValue.number(e.version()));
        obj.put("kind", DataValue.string(e.kind().name()));
        obj.put(
            "correlation",
            e.correlation()
                .<DataValue>map(k -> DataValue.string(k.toString()))
                .orElse(DataValue.nil())
        );
        obj.put("created", DataValue.number(e.createdAt().toEpochMilli()));
        obj.put("ttl", DataValue.number(e.ttl().toMillis()));
        obj.put("payload", e.payload());
        byte[] wire = format.encode(DataValue.object(obj)).getBytes(StandardCharsets.UTF_8);
        if (wire.length > maxBytes) {
            throw new IllegalArgumentException("Message bytes exceed limit");
        }
        return wire;
    }

    public MessageEnvelope decode(byte[] bytes) {
        if (Objects.requireNonNull(bytes).length > maxBytes) {
            throw new IllegalArgumentException("Message bytes exceed limit");
        }
        try {
            String text = StandardCharsets.UTF_8
                .newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString();
            var m = Codecs.OBJECT.decode(format.decode(text)).values();
            if (!m.keySet().equals(KEYS) || Codecs.INT.decode(m.get("wire")) != WIRE_VERSION) {
                throw new IllegalArgumentException("Unknown message wire schema");
            }
            return new MessageEnvelope(
                Codecs.UUID.decode(m.get("id")),
                NamespacedKey.parse(Codecs.STRING.decode(m.get("sender"))),
                Codecs.optional(Codecs.STRING)
                    .decode(m.get("target"))
                    .map(NamespacedKey::parse),
                NamespacedKey.parse(Codecs.STRING.decode(m.get("topic"))),
                Codecs.INT.decode(m.get("version")),
                Codecs.enumeration(MessageEnvelope.Kind.class).decode(m.get("kind")),
                Codecs.optional(Codecs.UUID).decode(m.get("correlation")),
                Instant.ofEpochMilli(Codecs.LONG.decode(m.get("created"))),
                Duration.ofMillis(Codecs.LONG.decode(m.get("ttl"))),
                m.get("payload")
            );
        } catch (CharacterCodingException e) {
            throw new IllegalArgumentException("Invalid message UTF-8", e);
        }
    }
}
