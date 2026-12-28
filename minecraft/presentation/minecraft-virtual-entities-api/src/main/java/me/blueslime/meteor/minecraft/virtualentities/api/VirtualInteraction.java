package me.blueslime.meteor.minecraft.virtualentities.api;

import java.util.*;

/**
 * Untrusted client intent, detached from any native channel or player. Consumers must reauthorize
 * gameplay.
 */
public record VirtualInteraction(
    UUID viewer,
    UUID session,
    UUID entity,
    Kind kind,
    Optional<Hand> hand,
    Optional<Hit> hit
) {
    public enum Kind {
        ATTACK,
        INTERACT,
        INTERACT_AT
    }

    public enum Hand {
        MAIN,
        OFF
    }

    public record Hit(
        float x,
        float y,
        float z
    ) {
        public Hit {
            if (!Float.isFinite(x)
                || !Float.isFinite(y)
                || !Float.isFinite(z)
                || Math.abs(x) > 16
                || Math.abs(y) > 16
                || Math.abs(z) > 16) {
                throw new IllegalArgumentException("Invalid hit vector");
            }
        }
    }

    public VirtualInteraction {
        Objects.requireNonNull(viewer);
        Objects.requireNonNull(session);
        Objects.requireNonNull(entity);
        Objects.requireNonNull(kind);
        Objects.requireNonNull(hand);
        Objects.requireNonNull(hit);
        if (kind == Kind.ATTACK && hand.isPresent()
            || kind == Kind.INTERACT_AT != hit.isPresent()
            || kind != Kind.ATTACK && hand.isEmpty()) {
            throw new IllegalArgumentException("Invalid interaction fields");
        }
    }
}
