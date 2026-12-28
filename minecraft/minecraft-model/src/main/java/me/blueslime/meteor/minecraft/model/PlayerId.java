package me.blueslime.meteor.minecraft.model;

import java.util.UUID;
import java.util.Objects;

/** Stable identity. No live native player or network address. */
public record PlayerId(
    UUID value
) {
    public PlayerId {
        Objects.requireNonNull(value);
    }
}
