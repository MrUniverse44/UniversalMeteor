package me.blueslime.meteor.minecraft.players.api;

import java.util.Optional;
import java.util.UUID;

/**
 * Optional native-adapter port for matching the exact live player handle to its local session
 * token. Implementations check reference identity, not just UUID. The handle is used transiently on
 * the native adapter's permitted thread.
 */
@FunctionalInterface
public interface NativePlayerSessions {
    Optional<UUID> sessionOf(Object nativePlayer);
}
