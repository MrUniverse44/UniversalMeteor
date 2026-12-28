package me.blueslime.meteor.messaging.channels;

import me.blueslime.meteor.serialization.api.*;
import java.util.*;

/**
 * Data-only text and optional typed object. Destination is a domain label, not a broker identity.
 */
public record ChannelPayload<T>(
    Optional<String> destination,
    List<String> messages,
    Optional<T> object
) {
    public ChannelPayload {
        Objects.requireNonNull(destination);
        Objects.requireNonNull(object);
        messages = List.copyOf(messages);
        if (destination.map(value -> value.length() > 256).orElse(false)
            || messages.size() > 128
            || messages.stream().anyMatch(value -> value.length() > 16_384)) {
            throw new IllegalArgumentException("Channel payload exceeds limits");
        }
    }

    public boolean empty() {
        return messages.isEmpty() && object.isEmpty();
    }

    static <T> Codec<ChannelPayload<T>> codec(Codec<T> objectCodec, boolean objects) {
        Objects.requireNonNull(objectCodec);
        return Codec.of(
            payload -> {
                if (!objects && payload.object().isPresent()) {
                    throw new IllegalArgumentException("Text channel does not carry objects");
                }
                return DataValue.object(
                    Map.of(
                        "destination",
                        Codecs.optional(Codecs.STRING).encode(payload.destination()),
                        "messages",
                        Codecs.list(Codecs.STRING).encode(payload.messages()),
                        "object",
                        Codecs.optional(objectCodec).encode(payload.object())
                    )
                );
            },
            wire -> {
                var fields = Codecs.OBJECT.decode(wire).values();
                if (!fields.keySet().equals(Set.of("destination", "messages", "object"))) {
                    throw new IllegalArgumentException("Invalid channel payload schema");
                }
                var object = Codecs.optional(objectCodec).decode(fields.get("object"));
                if (!objects && object.isPresent()) {
                    throw new IllegalArgumentException("Text channel does not carry objects");
                }
                return new ChannelPayload<>(
                    Codecs.optional(Codecs.STRING).decode(fields.get("destination")),
                    Codecs.list(Codecs.STRING).decode(fields.get("messages")),
                    object
                );
            }
        );
    }
}
