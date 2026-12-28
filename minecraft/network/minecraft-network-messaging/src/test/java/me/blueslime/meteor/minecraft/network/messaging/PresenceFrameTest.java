package me.blueslime.meteor.minecraft.network.messaging;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.messaging.api.MessageEnvelope;
import me.blueslime.meteor.messaging.codec.MessageCodec;
import me.blueslime.meteor.minecraft.model.*;
import me.blueslime.meteor.minecraft.network.api.BackendDirectory;
import org.junit.jupiter.api.Test;

import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

class PresenceFrameTest {
    static final NamespacedKey A = NamespacedKey.parse("test:a"),
        B = NamespacedKey.parse("test:b"),
        C = NamespacedKey.parse("test:c");
    static final UUID GENERATION = UUID.randomUUID();
    static final Duration LEASE = Duration.ofSeconds(2);

    static PresenceHeartbeat heartbeat(long seq, int count) {
        var playerRows = new ArrayList<PresenceHeartbeat.PlayerPresence>(count);
        for (int i = 0; i < count; i++) {
            playerRows.add(
                new PresenceHeartbeat.PlayerPresence(
                    new PlayerId(new UUID(0, i + 1)),
                    "Player" + i + "😀",
                    Optional.of(
                        new ServerId(NamespacedKey.parse("test:backend" + (i % 10)))
                    )
                )
            );
        }
        var backends = new ArrayList<PresenceHeartbeat.BackendPresence>();
        for (int i = 0; i < 10; i++) {
            backends.add(
                new PresenceHeartbeat.BackendPresence(
                    new ServerId(NamespacedKey.parse("test:backend" + i)),
                    BackendDirectory.Health.REACHABLE
                )
            );
        }
        return new PresenceHeartbeat(
            A,
            GENERATION,
            1,
            seq,
            PresenceHeartbeat.Role.PROXY,
            true,
            LEASE,
            playerRows,
            backends
        );
    }

    @Test
    void twentyThousandPlayersStayWithinWireLimitAndPublishAtomically() {
        var heartbeat = heartbeat(2, 20_000);
        var frames = PresenceFrame.split(heartbeat, 1_048_576);
        assertTrue(frames.size() > 1);
        assertTrue(frames.size() < 20);
        var clock = new AtomicLong(1);
        var directory = new PresenceDirectory(
            4,
            25_000,
            Duration.ofSeconds(1),
            Duration.ofMinutes(12),
            clock::get
        );
        assertTrue(directory.receive(A, heartbeat(1, 1)));
        assertEquals(1, directory.snapshot().uniqueOnline());
        var codec = new MessageCodec(1_048_576);
        var reversed = new ArrayList<>(frames);
        Collections.reverse(reversed);
        for (int i = 0; i < reversed.size(); i++) {
            var frame = reversed.get(i);
            var bytes = codec.encode(
                MessageEnvelope.event(
                    A,
                    Optional.empty(),
                    PresenceFrame.TOPIC.key(),
                    PresenceFrame.TOPIC.version(),
                    Instant.now(),
                    LEASE,
                    PresenceFrame.TOPIC.codec().encode(frame)
                )
            );
            assertTrue(bytes.length <= 1_048_576);
            var decoded = PresenceFrame.TOPIC.codec().decode(codec.decode(bytes).payload());
            assertEquals(frame, decoded);
            assertTrue(directory.receive(A, decoded, Duration.ZERO));
            if (i < reversed.size() - 1) {
                assertEquals(1, directory.snapshot().uniqueOnline());
                assertTrue(
                    directory.receive(
                        A,
                        decoded,
                        Duration.ZERO
                    )
                ); // duplicate part must not double-count/re-arm
            }
        }
        assertEquals(20_000, directory.snapshot().uniqueOnline());
        assertEquals(10, directory.snapshot().backendCounts().size());
        assertFalse(directory.receive(A, frames.getFirst(), Duration.ZERO));
    }

    @Test
    void newerSnapshotFencesOlderFragmentsAndWireAgeReducesLease() {
        var clock = new AtomicLong(1);
        var directory = new PresenceDirectory(
            4,
            400,
            Duration.ofSeconds(1),
            Duration.ofMinutes(12),
            clock::get
        );
        var older = PresenceFrame.split(heartbeat(1, 80), 4096);
        var newer = PresenceFrame.split(heartbeat(2, 40), 4096);
        assertTrue(older.size() > 1);
        assertTrue(newer.size() > 1);
        assertTrue(directory.receive(A, older.getFirst(), Duration.ZERO));
        assertTrue(directory.receive(A, newer.getFirst(), Duration.ofMillis(1500)));
        assertFalse(directory.receive(A, older.getLast(), Duration.ZERO));
        assertEquals(0, directory.snapshot().uniqueOnline());
        for (int i = 1; i < newer.size(); i++) {
            assertTrue(directory.receive(A, newer.get(i), Duration.ofMillis(1500)));
        }
        assertEquals(40, directory.snapshot().uniqueOnline());
        clock.addAndGet(Duration.ofMillis(500).toNanos());
        directory.sweep();
        assertEquals(PresenceDirectory.State.STALE, directory.snapshot().nodes().get(A).state());
        assertEquals(0, directory.snapshot().uniqueOnline());
    }

    @Test
    void incompleteFramesExpireAndCoverageDistinguishesPartial() {
        var clock = new AtomicLong(1);
        var directory = new PresenceDirectory(
            3,
            300,
            Duration.ofSeconds(1),
            Duration.ofMinutes(12),
            clock::get
        );
        var frames = PresenceFrame.split(heartbeat(1, 80), 4096);
        assertTrue(directory.receive(A, frames.getFirst(), Duration.ofMillis(1900)));
        clock.addAndGet(Duration.ofMillis(101).toNanos());
        directory.sweep();
        for (int i = 1; i < frames.size(); i++) {
            assertTrue(directory.receive(A, frames.get(i), Duration.ZERO));
        }
        assertEquals(0, directory.snapshot().uniqueOnline());
        assertTrue(directory.receive(A, heartbeat(2, 1)));
        assertEquals(
            PresenceDirectory.Coverage.PARTIAL,
            directory.snapshot().coverage(Set.of(A, B))
        );
        assertEquals(PresenceDirectory.Coverage.COMPLETE, directory.snapshot().coverage(Set.of(A)));
        var id = new PlayerId(new UUID(0, 1));
        var extra = new PlayerId(UUID.randomUUID());
        assertEquals(2, directory.snapshot().onlineIncludingLocal(Set.of(id, extra)));
        assertEquals(
            PresenceDirectory.Coverage.UNKNOWN,
            directory.snapshot().coverage(Set.of(B, C))
        );
    }
}
