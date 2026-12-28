package me.blueslime.meteor.messaging.api;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.serialization.api.Codec;
import java.util.Objects;

public record MessageTopic<T>(
    NamespacedKey key,
    int version,
    Codec<T> codec
) {
    public MessageTopic {
        Objects.requireNonNull(key);
        Objects.requireNonNull(codec);
        if (version < 1) {
            throw new IllegalArgumentException("Message version");
        }
    }
}
