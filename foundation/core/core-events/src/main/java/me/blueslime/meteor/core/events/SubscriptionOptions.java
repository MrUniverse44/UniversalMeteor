package me.blueslime.meteor.core.events;

import me.blueslime.meteor.core.api.NamespacedKey;
import java.util.Objects;

/** Owner is an explicit identity, not a class loader or a global registration key. */
public record SubscriptionOptions(
    NamespacedKey owner,
    EventPriority priority,
    boolean receiveCancelled
) {
    public SubscriptionOptions {
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(priority, "priority");
    }

    public static SubscriptionOptions of(NamespacedKey owner) {
        return new SubscriptionOptions(owner, EventPriority.NORMAL, false);
    }
}
