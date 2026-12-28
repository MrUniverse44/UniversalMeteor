package me.blueslime.meteor.minecraft.model;

import me.blueslime.meteor.core.api.NamespacedKey;
import java.util.Objects;

public record ServerId(
    NamespacedKey value
) {
    public ServerId {
        Objects.requireNonNull(value);
    }
}
