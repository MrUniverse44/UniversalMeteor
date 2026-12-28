package me.blueslime.meteor.messaging.api;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.serialization.api.DataValue;
import java.time.*;
import java.util.*;
import java.util.concurrent.CompletionStage;
import java.util.function.*;

public interface MessagingService extends AutoCloseable {
    NamespacedKey node();

    /** Maximum encoded wire bytes, when known. Useful for bounded protocol fragmentation. */
    default OptionalInt wireLimit() {
        return OptionalInt.empty();
    }

    CompletionStage<MessageTransport.Receipt> publish(MessageEnvelope message);

    CompletionStage<MessageEnvelope> request(
        NamespacedKey target,
        NamespacedKey topic,
        int version,
        DataValue payload,
        Duration timeout
    );

    MessageSubscription subscribe(
        NamespacedKey topic,
        int version,
        Consumer<MessageEnvelope> listener
    );

    MessageSubscription respond(
        NamespacedKey topic,
        int version,
        Function<MessageEnvelope, DataValue> responder
    );

    default <T> CompletionStage<MessageTransport.Receipt> send(
        MessageTopic<T> topic,
        Optional<NamespacedKey> target,
        T value,
        Duration ttl
    ) {
        return publish(
            MessageEnvelope.event(
                node(),
                target,
                topic.key(),
                topic.version(),
                Instant.now(),
                ttl,
                topic.codec().encode(value)
            )
        );
    }

    default <T> MessageSubscription subscribe(
        MessageTopic<T> topic,
        BiConsumer<MessageEnvelope, T> listener
    ) {
        return subscribe(
            topic.key(),
            topic.version(),
            m -> listener.accept(m, topic.codec().decode(m.payload()))
        );
    }

    default <Q, R> MessageSubscription respond(
        RequestTopic<Q, R> type,
        BiFunction<MessageEnvelope, Q, R> responder
    ) {
        return respond(
            type.key(),
            type.version(),
            m -> type.reply().encode(responder.apply(m, type.request().decode(m.payload())))
        );
    }

    default <Q, R> CompletionStage<R> request(
        NamespacedKey target,
        RequestTopic<Q, R> type,
        Q query,
        Duration timeout
    ) {
        return request(target, type.key(), type.version(), type.request().encode(query), timeout)
            .thenApply(m -> type.reply().decode(m.payload()));
    }

    @Override
    void close();
}
