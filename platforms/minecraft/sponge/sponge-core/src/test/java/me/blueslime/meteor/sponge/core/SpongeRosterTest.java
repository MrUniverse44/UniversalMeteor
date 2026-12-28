package me.blueslime.meteor.sponge.core;

import org.spongepowered.api.Server;
import org.spongepowered.api.entity.living.player.server.ServerPlayer;
import org.spongepowered.api.profile.GameProfile;
import org.junit.jupiter.api.Test;
import java.lang.reflect.Proxy;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import static org.junit.jupiter.api.Assertions.*;

class SpongeRosterTest {
    @SuppressWarnings("unchecked")
    static <T> T fake(Class<T> type, Function<String, Object> calls) {
        return (T) Proxy.newProxyInstance(
            type.getClassLoader(),
            new Class<?>[] { type },
            (proxy, method, args) -> calls.apply(method.getName())
        );
    }

    @Test
    void immutableNativeProjectionRequiresActiveMainThread() {
        var id = UUID.randomUUID();
        var main = new AtomicBoolean(true);
        var profile = fake(GameProfile.class, key -> key.equals("name") ? Optional.of("visible") : null);
        var player = fake(
            ServerPlayer.class,
            key -> switch (key) {
            case "uniqueId" -> id;
            case "profile" -> profile;
            case "isOnline" -> true;
            default -> throw new AssertionError(key);
            }
        );
        var nativePlayers = new ArrayList<>(List.of(player));
        var server = fake(
            Server.class,
            key -> switch (key) {
            case "onMainThread" -> main.get();
            case "onlinePlayers" -> nativePlayers;
            case "maxPlayers" -> 100;
            default -> throw new AssertionError(key);
            }
        );
        var roster = new SpongeRoster(server);
        assertThrows(IllegalStateException.class, roster::snapshot);
        roster.activate();
        var snapshot = roster.snapshot();
        nativePlayers.clear();
        assertEquals(100, snapshot.maxPlayers());
        assertEquals(id, snapshot.players().getFirst().id());
        assertEquals(Optional.of("visible"), snapshot.players().getFirst().name());
        assertTrue(roster.snapshot().players().isEmpty());
        assertThrows(UnsupportedOperationException.class, () -> snapshot.players().clear());
        main.set(false);
        assertThrows(IllegalStateException.class, roster::snapshot);
        main.set(true);
        roster.retire();
        assertThrows(IllegalStateException.class, roster::snapshot);
    }
}
