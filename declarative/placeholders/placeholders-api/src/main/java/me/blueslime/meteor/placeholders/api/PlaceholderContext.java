package me.blueslime.meteor.placeholders.api;

import java.util.*;

/** Detached inputs. Never retains platform objects. */
public record PlaceholderContext(
    Optional<UUID> player,
    Optional<String> server,
    Optional<String> network,
    Map<String, String> attributes
) {
    public PlaceholderContext {
        Objects.requireNonNull(player);
        Objects.requireNonNull(server);
        Objects.requireNonNull(network);
        attributes = Map.copyOf(attributes);
    }

    public static PlaceholderContext empty() {
        return new PlaceholderContext(
            Optional.empty(),
            Optional.empty(),
            Optional.empty(),
            Map.of()
        );
    }
}
