package me.blueslime.meteor.messaging.channels;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.messaging.api.MessageEnvelope;
import java.util.Objects;

/** Immutable metadata and typed data. No reflective class supplied by a sender. */
public record ChannelEvent<T>(
    NamespacedKey receiver,
    MessageEnvelope envelope,
    ChannelPayload<T> payload
) {
    public ChannelEvent {
        Objects.requireNonNull(receiver);
        Objects.requireNonNull(envelope);
        Objects.requireNonNull(payload);
    }

    public NamespacedKey channel() {
        return envelope.topic();
    }
}
