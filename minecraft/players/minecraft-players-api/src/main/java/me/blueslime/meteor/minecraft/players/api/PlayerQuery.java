package me.blueslime.meteor.minecraft.players.api;

import me.blueslime.meteor.minecraft.model.ServerId;
import me.blueslime.meteor.minecraft.model.WorldId;
import java.time.Instant;
import java.util.*;
import java.util.function.Predicate;

/**
 * Detached roster filters. Visibility is explicit consumer policy, not inferred from names or SDK
 * objects.
 */
public record PlayerQuery(
    Optional<ServerId> server,
    Optional<WorldId> world,
    Optional<String> namePrefix,
    Optional<Instant> observedAfter,
    int limit,
    Predicate<PlayerSnapshot> visible
) {
    public PlayerQuery {
        Objects.requireNonNull(server);
        Objects.requireNonNull(world);
        Objects.requireNonNull(namePrefix);
        Objects.requireNonNull(observedAfter);
        namePrefix = namePrefix.map(name -> name.toLowerCase(Locale.ROOT));
        if (limit < 1) {
            throw new IllegalArgumentException("Positive player limit required");
        }
        Objects.requireNonNull(visible);
    }

    public static PlayerQuery all(int limit) {
        return new PlayerQuery(
            Optional.empty(),
            Optional.empty(),
            Optional.empty(),
            Optional.empty(),
            limit,
            player -> true
        );
    }

    /** Caller policy must evaluate detached/cached fields. Never call native player APIs here. */
    public boolean matches(PlayerSnapshot player) {
        return (server.isEmpty() || server.equals(player.server()))
            && (world.isEmpty()
                || player.location().map(location -> location.world()).equals(world))
            && (namePrefix.isEmpty()
                || player.name()
                    .toLowerCase(Locale.ROOT)
                    .startsWith(namePrefix.orElseThrow()))
            && (observedAfter.isEmpty()
                || !player.observedAt().isBefore(observedAfter.orElseThrow()))
            && visible.test(player);
    }

    public List<PlayerSnapshot> select(PlayerDirectory.View view) {
        return view.players().values().stream()
            .filter(this::matches)
            .sorted(Comparator.comparing(player -> player.id().value()))
            .limit(limit)
            .toList();
    }
}
