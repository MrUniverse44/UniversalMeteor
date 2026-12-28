package me.blueslime.meteor.minecraft.players.commands;

import me.blueslime.meteor.commands.api.*;
import me.blueslime.meteor.minecraft.model.PlayerId;
import me.blueslime.meteor.minecraft.players.api.*;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PlayerArgumentsTest {
    private PlayerSnapshot player(String name) {
        return new PlayerSnapshot(
            new PlayerId(UUID.randomUUID()),
            UUID.randomUUID(),
            name,
            Optional.empty(),
            Optional.empty(),
            Locale.ROOT,
            Instant.EPOCH
        );
    }

    @Test
    void onlineLookupUsesDetachedSnapshotExactNameAndUuid() throws Exception {
        var alex = player("Alex");
        var other = player("alex");
        var sam = player("Sam");
        PlayerDirectory directory = () -> new PlayerDirectory.View(
            1,
            Map.of(alex.id(), alex, other.id(), other, sam.id(), sam)
        );
        var type = PlayerArguments.online(directory);
        assertEquals(sam, type.parse("sam"));
        assertEquals(alex, type.parse(alex.id().value().toString()));
        assertThrows(ArgumentParseException.class, () -> type.parse("ALEX"));
        assertThrows(ArgumentParseException.class, () -> type.parse("missing"));
        assertEquals(List.of("Sam"), type.suggest(null, ArgumentValues.empty(), "s"));
        assertEquals(sam.id(), PlayerArguments.onlineId(directory).parse("Sam"));
    }

    @Test
    void offlineUsesOnlyExplicitIndex() throws Exception {
        var cached = new PlayerArguments.OfflinePlayer(new PlayerId(UUID.randomUUID()), "cached");
        var type = PlayerArguments.offline(
            new PlayerArguments.OfflineIndex() {
                public Optional<PlayerArguments.OfflinePlayer> byId(PlayerId id) {
                    return cached.id().equals(id)
                        ? Optional.of(cached)
                        : Optional.empty();
                }

                public List<PlayerArguments.OfflinePlayer> byName(String name) {
                    return name.equalsIgnoreCase(cached.name())
                        ? List.of(cached)
                        : List.of();
                }

                public List<String> suggest(String prefix) {
                    return cached.name().startsWith(prefix)
                        ? List.of(cached.name())
                        : List.of();
                }
            }
        );
        assertEquals(cached, type.parse("CACHED"));
        assertEquals(cached, type.parse(cached.id().value().toString()));
        assertThrows(ArgumentParseException.class, () -> type.parse("not-in-cache"));
        assertEquals(List.of("cached"), type.suggest(null, ArgumentValues.empty(), "ca"));
    }
}
