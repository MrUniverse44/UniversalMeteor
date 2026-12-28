package me.blueslime.meteor.minecraft.players.api;

import me.blueslime.meteor.minecraft.model.PlayerId;
import java.util.*;

public interface PlayerDirectory {
    record View(
        long revision,
        Map<PlayerId, PlayerSnapshot> players
    ) {
        public View {
            if (revision < 0) {
                throw new IllegalArgumentException("Negative revision");
            }
            players = Map.copyOf(players);
        }
    }

    View snapshot();

    default Optional<PlayerSnapshot> find(PlayerId id) {
        return Optional.ofNullable(snapshot().players().get(id));
    }

    default List<PlayerSnapshot> findByName(String name) {
        return snapshot().players().values().stream()
            .filter(p -> p.name().equalsIgnoreCase(name))
            .sorted(Comparator.comparing(p -> p.id().value()))
            .toList();
    }

    default List<PlayerSnapshot> query(PlayerQuery query) {
        return Objects.requireNonNull(query).select(snapshot());
    }

    interface Mutable extends PlayerDirectory {
        void join(PlayerSnapshot player);

        boolean update(PlayerSnapshot player);

        /** Existing sessions only, returns number accepted (including unchanged). */
        default int updateBatch(Collection<PlayerSnapshot> players) {
            var unique = new LinkedHashMap<PlayerId, PlayerSnapshot>();
            for (var player : players) {
                if (unique.putIfAbsent(player.id(), player) != null) {
                    throw new IllegalArgumentException("Duplicate batch player");
                }
            }
            int accepted = 0;
            for (var player : unique.values()) {
                if (update(player)) {
                    accepted++;
                }
            }
            return accepted;
        }

        boolean leave(PlayerId id, UUID session);
    }
}
