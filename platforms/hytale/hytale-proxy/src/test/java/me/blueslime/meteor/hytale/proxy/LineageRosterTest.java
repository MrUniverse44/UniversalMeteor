package me.blueslime.meteor.hytale.proxy;

import ru.hytalemodding.lineage.api.backend.*;
import ru.hytalemodding.lineage.api.player.*;
import org.junit.jupiter.api.Test;
import java.lang.reflect.Proxy;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import static org.junit.jupiter.api.Assertions.*;

class LineageRosterTest {
    @SuppressWarnings("unchecked")
    static <T> T fake(Class<T> type, Function<String, Object> calls) {
        return (T) Proxy.newProxyInstance(
            type.getClassLoader(),
            new Class<?>[] { type },
            (proxy, method, args) -> calls.apply(method.getName())
        );
    }

    @Test
    void explicitCallerAndRetirementGuardImmutableNativeSnapshot() {
        var owner = new AtomicBoolean(true);
        var id = UUID.randomUUID();
        var player = fake(
            ProxyPlayer.class,
            key -> switch (key) {
            case "getId" -> id;
            case "getUsername" -> "player";
            case "getBackendId" -> "lobby";
            case "getState" -> PlayerState.PLAYING;
            default -> throw new AssertionError(key);
            }
        );
        var nativePlayers = new ArrayList<>(List.of(player));
        var players = fake(PlayerManager.class, key -> key.equals("all") ? nativePlayers : null);
        var backends = fake(
            BackendRegistry.class,
            key -> key.equals("all")
                ? List.of(new BackendInfo("lobby", "localhost", 5520))
                : null
        );
        var roster = new LineageRoster(players, backends, owner::get);
        assertThrows(IllegalStateException.class, roster::snapshot);
        roster.activate();
        var observed = roster.snapshot();
        nativePlayers.clear();
        assertEquals(id, observed.players().getFirst().id());
        assertEquals(List.of("lobby"), observed.configuredBackendIds());
        assertTrue(roster.snapshot().players().isEmpty());
        assertThrows(UnsupportedOperationException.class, () -> observed.players().clear());
        owner.set(false);
        assertThrows(IllegalStateException.class, roster::snapshot);
        owner.set(true);
        roster.retire();
        assertThrows(IllegalStateException.class, roster::snapshot);
    }
}
