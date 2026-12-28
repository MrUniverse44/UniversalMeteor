package me.blueslime.meteor.messaging.channels;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.messaging.api.*;
import me.blueslime.meteor.serialization.api.Codec;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.CompletionStage;

public final class ObjectChannel<T> implements MessageChannel<T> {
    private final MessageTopic<ChannelPayload<T>> topic;
    private final Duration ttl;

    public ObjectChannel(NamespacedKey id, int version, Duration ttl, Codec<T> codec) {
        this.ttl = MessageChannel.validTtl(ttl);
        topic = new MessageTopic<>(id, version, ChannelPayload.codec(codec, true));
    }

    @Override
    public MessageTopic<ChannelPayload<T>> topic() {
        return topic;
    }

    @Override
    public Duration ttl() {
        return ttl;
    }

    public CompletionStage<MessageTransport.Receipt> send(
        MessagingService bus,
        Optional<NamespacedKey> target,
        T object,
        Optional<String> destination,
        String... messages
    ) {
        return send(
            bus,
            target,
            new ChannelPayload<>(destination, List.of(messages), Optional.of(object))
        );
    }
}
