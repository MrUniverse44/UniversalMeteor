package me.blueslime.meteor.bukkit.interactions;

import java.util.Objects;

/**
 * Bukkit exposes no distinction between predictively cancelled air interactions and cancellation by
 * another plugin. Default is fail closed. An explicit rule can allow its custom action for air-only
 * cancellation. Native effects remain denied in both cases.
 */
public final class InteractionGate {
    private InteractionGate() {}

    public enum AirCancellation {
        DENY,
        ALLOW_AIR_CUSTOM_ACTION
    }

    public static boolean allowCustom(
        boolean managed,
        boolean ownsExactSlot,
        boolean previouslyCancelled,
        boolean airOnly,
        AirCancellation policy
    ) {
        Objects.requireNonNull(policy);
        return managed
            && ownsExactSlot
            && (!previouslyCancelled
                || airOnly && policy == AirCancellation.ALLOW_AIR_CUSTOM_ACTION);
    }
}
