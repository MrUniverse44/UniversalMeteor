package me.blueslime.meteor.minecraft.model;

import me.blueslime.meteor.core.api.NamespacedKey;
import java.util.Objects;

public record WorldId(
    NamespacedKey value
) {
    public WorldId {
        Objects.requireNonNull(value);
    }
}
