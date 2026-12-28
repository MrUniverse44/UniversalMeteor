package me.blueslime.meteor.messaging.channels;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.messaging.api.MessageEnvelope;
import me.blueslime.meteor.serialization.api.*;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;

/** Explicit legacy payload mapping. Never loads a class named by an incoming message. */
public final class LegacyChannelBridge {
    private LegacyChannelBridge() {}

    public static ChannelPayload<Void> text(DataValue wire) {
        if (wire instanceof DataValue.StringValue s) {
            return new ChannelPayload<>(Optional.empty(), List.of(s.value()), Optional.empty());
        }
        var fields = Codecs.OBJECT.decode(wire).values();
        requireType(fields, "text", Set.of("type", "destiny", "messages"));
        return new ChannelPayload<>(destination(fields), messages(fields), Optional.empty());
    }

    public static <T> ChannelPayload<T> object(
        DataValue wire,
        Set<String> allowedClassNames,
        Codec<T> codec
    ) {
        Objects.requireNonNull(codec);
        allowedClassNames = Set.copyOf(allowedClassNames);
        var fields = Codecs.OBJECT.decode(wire).values();
        requireType(fields, "object", Set.of("type", "destiny", "messages", "class", "data"));
        if (!allowedClassNames.contains(Codecs.STRING.decode(fields.get("class")))) {
            throw new SecurityException("Legacy object class not explicitly mapped");
        }
        return new ChannelPayload<>(
            destination(fields),
            messages(fields),
            Optional.of(codec.decode(fields.get("data")))
        );
    }

    private static void requireType(
        Map<String, DataValue> fields,
        String type,
        Set<String> expected
    ) {
        if (!expected.containsAll(fields.keySet())
            || !fields.containsKey("type")
            || !type.equals(Codecs.STRING.decode(fields.get("type")))
            || type.equals("object")
                && (!fields.containsKey("class") || !fields.containsKey("data"))) {
            throw new IllegalArgumentException("Legacy channel schema");
        }
    }

    private static Optional<String> destination(Map<String, DataValue> fields) {
        return Codecs.optional(Codecs.STRING)
            .decode(fields.getOrDefault("destiny", DataValue.nil()))
            .filter(value -> !value.isEmpty());
    }

    private static List<String> messages(Map<String, DataValue> fields) {
        return Codecs.optional(Codecs.list(Codecs.STRING))
            .decode(fields.getOrDefault("messages", DataValue.nil()))
            .orElse(List.of());
    }

    /**
     * Caller supplies a stable source delivery ID (e.g. stream entry ID), not a hash of payload
     * text.
     */
    public static <T> MessageEnvelope envelope(
        NamespacedKey sender,
        Optional<NamespacedKey> target,
        MessageChannel<T> channel,
        ChannelPayload<T> payload,
        String sourceNamespace,
        String sourceDeliveryId,
        Instant sourceCreatedAt
    ) {
        if (Objects.requireNonNull(sourceNamespace).isBlank()
            || sourceNamespace.length() > 256
            || sourceNamespace.indexOf('\0') >= 0
            || Objects.requireNonNull(sourceDeliveryId).isBlank()
            || sourceDeliveryId.length() > 256
            || sourceDeliveryId.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("Stable source delivery identity required");
        }
        var id = UUID.nameUUIDFromBytes(
            (sender
                + "\0"
                + sourceNamespace
                + "\0"
                + channel.topic().key()
                + "\0"
                + channel.topic().version()
                + "\0"
                + sourceDeliveryId)
                .getBytes(StandardCharsets.UTF_8)
        );
        return new MessageEnvelope(
            id,
            sender,
            target,
            channel.topic().key(),
            channel.topic().version(),
            MessageEnvelope.Kind.EVENT,
            Optional.empty(),
            Instant.ofEpochMilli(sourceCreatedAt.toEpochMilli()),
            channel.ttl(),
            channel.topic().codec().encode(payload)
        );
    }
}
