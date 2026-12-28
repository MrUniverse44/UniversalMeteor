package me.blueslime.meteor.messaging.api;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.serialization.api.Codec;
import java.util.Objects;

public record RequestTopic<Q, R>(
    NamespacedKey key,
    int version,
    Codec<Q> request,
    Codec<R> reply
) {
    public RequestTopic {
        Objects.requireNonNull(key);
        Objects.requireNonNull(request);
        Objects.requireNonNull(reply);
        if (version < 1) {
            throw new IllegalArgumentException("Message version");
        }
    }
}
