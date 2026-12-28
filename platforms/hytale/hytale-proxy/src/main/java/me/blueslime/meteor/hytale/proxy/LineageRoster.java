package me.blueslime.meteor.hytale.proxy;

import ru.hytalemodding.lineage.api.backend.BackendRegistry;
import ru.hytalemodding.lineage.api.player.PlayerManager;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

/** Observed proxy metadata, not authenticated identity or backend health. No native refs escape. */
public final class LineageRoster {
    public record Player(
        UUID id,
        String username,
        String state,
        Optional<String> backend
    ) {
        public Player {
            Objects.requireNonNull(id);
            Objects.requireNonNull(username);
            Objects.requireNonNull(state);
            Objects.requireNonNull(backend);
        }
    }

    public record Snapshot(
        List<Player> players,
        List<String> configuredBackendIds
    ) {
        public Snapshot {
            players = List.copyOf(players);
            configuredBackendIds = List.copyOf(configuredBackendIds);
        }
    }

    private final PlayerManager players;
    private final BackendRegistry backends;
    private final BooleanSupplier allowedCaller;
    private final AtomicBoolean active = new AtomicBoolean();

    LineageRoster(PlayerManager players, BackendRegistry backends, BooleanSupplier allowedCaller) {
        this.players = Objects.requireNonNull(players);
        this.backends = Objects.requireNonNull(backends);
        this.allowedCaller = Objects.requireNonNull(allowedCaller);
    }

    void activate() {
        active.set(true);
    }

    void retire() {
        active.set(false);
    }

    /** Call from a native proxy callback authorized by the embedding mod. */
    public Snapshot snapshot() {
        if (!active.get() || !allowedCaller.getAsBoolean()) {
            throw new IllegalStateException("Lineage host inactive or wrong roster caller");
        }
        var roster = players.all().stream()
            .map(
                p -> new Player(
                    p.getId(),
                    p.getUsername(),
                    p.getState().name(),
                    Optional.ofNullable(p.getBackendId())
                )
            )
            .sorted(Comparator.comparing(Player::id))
            .toList();
        var destinations = backends.all().stream().map(b -> b.getId()).distinct().sorted().toList();
        if (!active.get()) {
            throw new IllegalStateException("Lineage host retired during snapshot");
        }
        return new Snapshot(roster, destinations);
    }
}
