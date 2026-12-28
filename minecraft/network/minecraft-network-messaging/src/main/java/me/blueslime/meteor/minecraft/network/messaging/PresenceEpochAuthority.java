package me.blueslime.meteor.minecraft.network.messaging;

import me.blueslime.meteor.core.api.NamespacedKey;

/**
 * Authoritative durable fencing counter, scoped to one deployment and logical node. A publisher
 * must acquire a new positive epoch on each activation. A receiver accepts only the current epoch.
 * Implementations must fail closed if unavailable.
 */
public interface PresenceEpochAuthority {
    long acquire(NamespacedKey node);

    boolean current(NamespacedKey node, long epoch);
}
