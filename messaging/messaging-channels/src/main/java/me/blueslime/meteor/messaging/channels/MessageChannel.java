package me.blueslime.meteor.messaging.channels;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.messaging.api.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;

/** Reusable channel definition. Sending and subscribing are bound to an explicit bus. */
public interface MessageChannel<T> {
    MessageTopic<ChannelPayload<T>> topic();

    Duration ttl();

    default CompletionStage<MessageTransport.Receipt> send(
        MessagingService bus,
        Optional<NamespacedKey> target,
        ChannelPayload<T> payload
    ) {
        return bus.send(topic(), target, payload, ttl());
    }

    default MessageSubscription subscribe(
        MessagingService bus,
        Consumer<ChannelEvent<T>> listener
    ) {
        Objects.requireNonNull(bus);
        Objects.requireNonNull(listener);
        return bus.subscribe(
            topic(),
            (envelope, payload) -> listener.accept(new ChannelEvent<>(bus.node(), envelope, payload))
        );
    }

    static Duration validTtl(Duration ttl) {
        Objects.requireNonNull(ttl);
        if (ttl.toMillis() < 1
            || ttl.compareTo(Duration.ofMinutes(10)) > 0
            || !ttl.equals(Duration.ofMillis(ttl.toMillis()))) {
            throw new IllegalArgumentException("Channel TTL");
        }
        return ttl;
    }
}
