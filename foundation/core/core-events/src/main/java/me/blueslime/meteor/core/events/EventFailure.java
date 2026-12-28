package me.blueslime.meteor.core.events;

import me.blueslime.meteor.core.api.NamespacedKey;
import java.util.Objects;

/** Handler failure is nullable and recorded separately, never replacing the original cause. */
public record EventFailure(
    long subscriptionId,
    NamespacedKey owner,
    Class<? extends Event> eventType,
    Exception cause,
    Exception handlerFailure
) {
    public EventFailure {
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(eventType, "eventType");
        Objects.requireNonNull(cause, "cause");
    }
}
