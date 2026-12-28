package me.blueslime.meteor.minecraft.network.messaging;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.minecraft.model.PlayerId;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.UncheckedIOException;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import static org.junit.jupiter.api.Assertions.*;

class PresenceEpochTest {
    private static final NamespacedKey A = NamespacedKey.parse("test:a"),
        B = NamespacedKey.parse("test:b");
    @TempDir
    Path directory;

    @Test
    void fileAuthoritySurvivesReopenAndConcurrentActivation() throws Exception {
        var first = new FilePresenceEpochAuthority(directory);
        assertEquals(1, first.acquire(A));
        assertTrue(first.current(A, 1));
        var reopened = new FilePresenceEpochAuthority(directory);
        assertEquals(2, reopened.acquire(A));
        assertFalse(first.current(A, 1));
        assertEquals(1, first.acquire(B));
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var values = new ArrayList<Future<Long>>();
            for (int i = 0; i < 16; i++) {
                values.add(
                    executor.submit(
                        () -> new FilePresenceEpochAuthority(directory).acquire(A)
                    )
                );
            }
            var unique = new HashSet<Long>();
            for (var value : values) {
                unique.add(value.get(5, TimeUnit.SECONDS));
            }
            assertEquals(16, unique.size());
            assertTrue(reopened.current(A, 18));
        }
    }

    @Test
    void epochSupersedesClockRollbackAndTombstoneExpiry() {
        var clock = new AtomicLong();
        var view = new PresenceDirectory(
            4,
            100,
            Duration.ofSeconds(1),
            Duration.ofMinutes(12),
            clock::get
        );
        var older = beat(1, UUID.randomUUID(), 1000, 1, 1);
        var next = beat(2, UUID.randomUUID(), 1, 1, 2); // wall-clock moves backwards
        assertTrue(view.receive(A, older));
        assertTrue(view.receive(A, next));
        assertEquals(2, view.snapshot().uniqueOnline());
        assertFalse(view.receive(A, beat(1, older.incarnation(), 10_000, 100, 3)));
        assertFalse(view.receive(A, beat(2, UUID.randomUUID(), 10_000, 2, 3)));
        clock.addAndGet(Duration.ofMinutes(13).toNanos());
        view.sweep();
        assertTrue(view.snapshot().nodes().isEmpty());
        assertFalse(view.receive(A, beat(1, older.incarnation(), 99_999, 999, 3)));
        assertFalse(view.receive(A, beat(0, UUID.randomUUID(), 99_999, 999, 3)));
    }

    @Test
    void fencedWireAndPartialAssemblyInvalidateOlderGeneration() {
        var epoch2 = beat(2, UUID.randomUUID(), 1, 1, 40);
        var frames = PresenceFrame.split(epoch2, 4096);
        assertTrue(frames.size() > 1);
        var decoded = PresenceFrame.FENCED_TOPIC
            .codec()
            .decode(PresenceFrame.FENCED_TOPIC.codec().encode(frames.getFirst()));
        assertEquals(frames.getFirst(), decoded);
        assertEquals(2, decoded.fragment().fencingEpoch());
        assertThrows(
            IllegalArgumentException.class,
            () -> PresenceFrame.TOPIC.codec().encode(frames.getFirst())
        );
        var view = new PresenceDirectory(4, 100, Duration.ofSeconds(1), Duration.ofMinutes(12));
        assertTrue(view.receive(A, beat(1, UUID.randomUUID(), 1000, 1, 1)));
        assertTrue(view.receive(A, decoded, Duration.ZERO));
        assertEquals(PresenceDirectory.State.UNKNOWN, view.snapshot().nodes().get(A).state());
        assertEquals(0, view.snapshot().uniqueOnline());
        for (int i = 1; i < frames.size(); i++) {
            assertTrue(view.receive(A, frames.get(i), Duration.ZERO));
        }
        assertEquals(40, view.snapshot().uniqueOnline());
        assertEquals(2, view.snapshot().nodes().get(A).heartbeat().fencingEpoch());
    }

    private static PresenceHeartbeat beat(
        long epoch,
        UUID incarnation,
        long wall,
        long seq,
        int players
    ) {
        var rows = new ArrayList<PresenceHeartbeat.PlayerPresence>();
        for (int i = 0; i < players; i++) {
            rows.add(
                new PresenceHeartbeat.PlayerPresence(
                    new PlayerId(new UUID(0, i + 1)),
                    "Player" + i,
                    Optional.empty()
                )
            );
        }
        return new PresenceHeartbeat(
            A,
            incarnation,
            wall,
            seq,
            PresenceHeartbeat.Role.BACKEND,
            true,
            Duration.ofSeconds(2),
            rows,
            List.of(),
            epoch
        );
    }
}
