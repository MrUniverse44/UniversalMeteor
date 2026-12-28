package me.blueslime.meteor.messaging.channels;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.messaging.api.*;
import me.blueslime.meteor.serialization.api.Codec;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.CompletionStage;

public final class TextChannel implements MessageChannel<Void> {
    private final MessageTopic<ChannelPayload<Void>> topic;
    private final Duration ttl;

    public TextChannel(NamespacedKey id, int version, Duration ttl) {
        this.ttl = MessageChannel.validTtl(ttl);
        Codec<Void> absent = Codec.of(
            value -> {
                throw new IllegalArgumentException("Text channel object");
            },
            wire -> {
                throw new IllegalArgumentException("Text channel object");
            }
        );
        topic = new MessageTopic<>(id, version, ChannelPayload.codec(absent, false));
    }

    @Override
    public MessageTopic<ChannelPayload<Void>> topic() {
        return topic;
    }

    @Override
    public Duration ttl() {
        return ttl;
    }

    public CompletionStage<MessageTransport.Receipt> send(
        MessagingService bus,
        Optional<NamespacedKey> target,
        Optional<String> destination,
        String... messages
    ) {
        return send(
            bus,
            target,
            new ChannelPayload<>(destination, List.of(messages), Optional.empty())
        );
    }
}
