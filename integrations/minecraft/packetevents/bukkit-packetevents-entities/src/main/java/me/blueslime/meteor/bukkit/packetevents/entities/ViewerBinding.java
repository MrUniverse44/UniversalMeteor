package me.blueslime.meteor.bukkit.packetevents.entities;

import java.util.*;

/**
 * Channel identity is deliberate: a UUID and even an equal wrapper are insufficient after
 * reconnect.
 */
record ViewerBinding(
    UUID session,
    Object channel
) {
    ViewerBinding {
        Objects.requireNonNull(session);
        Objects.requireNonNull(channel);
    }

    boolean matches(UUID session, Object channel) {
        return this.session.equals(session) && this.channel == channel;
    }
}
