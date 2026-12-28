package me.blueslime.meteor.bukkit.ui;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/** Generation-aware session replacement. Stale close events cannot remove their successor. */
public final class SessionRegistry<T> {
    public record Session<T>(
        UUID generation,
        T value
    ) {
        public Session {
            Objects.requireNonNull(generation);
            Objects.requireNonNull(value);
        }
    }

    private final ConcurrentHashMap<UUID, Session<T>> sessions = new ConcurrentHashMap<>();

    public Optional<Session<T>> replace(UUID player, Session<T> session) {
        return Optional.ofNullable(sessions.put(player, session));
    }

    public Optional<Session<T>> current(UUID player) {
        return Optional.ofNullable(sessions.get(player));
    }

    public boolean remove(UUID player, Session<T> expected) {
        return sessions.remove(player, expected);
    }

    public Map<UUID, Session<T>> snapshot() {
        return Map.copyOf(sessions);
    }
}
