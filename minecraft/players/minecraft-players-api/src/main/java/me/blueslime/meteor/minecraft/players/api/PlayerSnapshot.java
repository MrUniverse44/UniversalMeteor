package me.blueslime.meteor.minecraft.players.api;

import me.blueslime.meteor.minecraft.model.*;
import java.time.Instant;
import java.util.*;

/** Local presence only, never a live SDK player or IP address. */
public record PlayerSnapshot(
    PlayerId id,
    UUID session,
    String name,
    Optional<ServerId> server,
    Optional<MinecraftLocation> location,
    Locale locale,
    Instant observedAt
) {
    public PlayerSnapshot {
        Objects.requireNonNull(id);
        Objects.requireNonNull(session);
        if (Objects.requireNonNull(name).isBlank() || name.length() > 64) {
            throw new IllegalArgumentException("Invalid name");
        }
        Objects.requireNonNull(server);
        Objects.requireNonNull(location);
        Objects.requireNonNull(locale);
        Objects.requireNonNull(observedAt);
    }
}
