package me.blueslime.meteor.quality.integration;

import me.blueslime.meteor.messaging.runtime.*;
import me.blueslime.meteor.minecraft.network.messaging.*;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.minecraft.model.*;
import me.blueslime.meteor.testkit.ManualClock;
import java.time.*;
import java.util.*;

class PresenceDirectoryTest {
    final NamespacedKey A = NamespacedKey.parse("test:a"), B = NamespacedKey.parse("test:b");
    final PlayerId P = new PlayerId(UUID.randomUUID());
    final UUID G = UUID.randomUUID();

    PresenceHeartbeat beat(
        NamespacedKey node,
        UUID gen,
        long started,
        long seq,
        boolean online,
        List<PresenceHeartbeat.PlayerPresence> players
    ) {
        return new PresenceHeartbeat(
            node,
            gen,
            started,
            seq,
            PresenceHeartbeat.Role.PROXY,
            online,
            Duration.ofSeconds(2),
            players,
            List.of()
        );
    }

    @Test
    void dedupAndExpiry() {
        var clock = new ManualClock(Instant.EPOCH);
        var d = new PresenceDirectory(
            10,
            100,
            Duration.ofSeconds(2),
            Duration.ofMinutes(12),
            clock::nanoTime
        );
        var p = new PresenceHeartbeat.PlayerPresence(P, "Test", Optional.of(new ServerId(A)));
        assertTrue(d.receive(A, beat(A, G, 1, 1, true, List.of(p))));
        assertTrue(d.receive(B, beat(B, UUID.randomUUID(), 2, 1, true, List.of(p))));
        assertEquals(1, d.snapshot().uniqueOnline());
        assertEquals(1, d.snapshot().backendCounts().get(new ServerId(A)));
        assertEquals(1, d.snapshot().onlineOrLocal(8));
        clock.advance(Duration.ofSeconds(2));
        d.sweep();
        assertEquals(PresenceDirectory.State.STALE, d.snapshot().nodes().get(A).state());
        assertEquals(8, d.snapshot().onlineOrLocal(8));
        clock.advance(Duration.ofSeconds(2));
        d.sweep();
        assertEquals(PresenceDirectory.State.UNKNOWN, d.snapshot().nodes().get(A).state());
    }

    @Test
    void generationAndSpoof() {
        var clock = new ManualClock(Instant.EPOCH);
        var d = new PresenceDirectory(
            2,
            10,
            Duration.ofSeconds(1),
            Duration.ofMinutes(12),
            clock::nanoTime
        );
        var old = beat(A, G, 1, 5, true, List.of());
        assertTrue(d.receive(A, old));
        assertFalse(d.receive(A, beat(A, G, 1, 4, true, List.of())));
        var next = UUID.randomUUID();
        assertTrue(d.receive(A, beat(A, next, 2, 1, true, List.of())));
        assertFalse(d.receive(A, beat(A, G, 1, 9, true, List.of())));
        assertFalse(d.receive(B, beat(A, next, 2, 2, true, List.of())));
        assertEquals(0, d.snapshot().onlineOrLocal(5));
        assertTrue(d.receive(A, beat(A, next, 2, 2, false, List.of())));
        assertFalse(d.receive(A, beat(A, next, 2, 3, true, List.of())));
        assertEquals(5, d.snapshot().onlineOrLocal(5));
    }

    @Test
    void codec() {
        var h = beat(
            A,
            G,
            1,
            1,
            true,
            List.of(
                new PresenceHeartbeat.PlayerPresence(
                    P,
                    "player",
                    Optional.empty()
                )
            )
        );
        assertEquals(
            h,
            PresenceHeartbeat.TOPIC.codec().decode(PresenceHeartbeat.TOPIC.codec().encode(h))
        );
    }
}
