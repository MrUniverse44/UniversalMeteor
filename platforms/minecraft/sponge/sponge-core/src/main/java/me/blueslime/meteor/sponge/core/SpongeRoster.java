package me.blueslime.meteor.sponge.core;

import org.spongepowered.api.Server;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** Guarded, detached snapshot on the native server thread. */
public final class SpongeRoster {
    public record Player(
        UUID id,
        Optional<String> name
    ) {
        public Player {
            Objects.requireNonNull(id);
            name = Objects.requireNonNull(name);
        }
    }

    public record Snapshot(
        int maxPlayers,
        List<Player> players
    ) {
        public Snapshot {
            if (maxPlayers < 0) {
                throw new IllegalArgumentException("Negative capacity");
            }
            players = List.copyOf(players);
        }
    }

    private final Server server;
    private final AtomicBoolean active = new AtomicBoolean();

    SpongeRoster(Server server) {
        this.server = Objects.requireNonNull(server);
    }

    void activate() {
        active.set(true);
    }

    void retire() {
        active.set(false);
    }

    public Snapshot snapshot() {
        if (!active.get() || !server.onMainThread()) {
            throw new IllegalStateException(
                "An active Sponge host on its server thread is required"
            );
        }
        var players = server.onlinePlayers().stream()
            .filter(p -> p.isOnline())
            .map(p -> new Player(p.uniqueId(), p.profile().name()))
            .sorted(Comparator.comparing(Player::id))
            .toList();
        return new Snapshot(server.maxPlayers(), players);
    }
}
