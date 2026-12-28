package me.blueslime.meteor.minecraft.players.runtime;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import me.blueslime.meteor.minecraft.players.api.*;
import me.blueslime.meteor.minecraft.model.*;
import me.blueslime.meteor.core.events.EventBus;
import java.time.*;
import java.util.*;

class PlayersTest {
    final PlayerId id = new PlayerId(UUID.randomUUID());

    PlayerSnapshot p(UUID token, Instant date) {
        return new PlayerSnapshot(
            id,
            token,
            "Justin",
            Optional.empty(),
            Optional.empty(),
            Locale.ENGLISH,
            date
        );
    }

    @Test
    void reconnectAndOldLeave() {
        try (var bus = new EventBus();
            var dir = new LocalPlayers(bus, 4)) {
            var a = UUID.randomUUID();
            var b = UUID.randomUUID();
            dir.join(p(a, Instant.EPOCH));
            var old = dir.snapshot();
            dir.join(p(b, Instant.now()));
            assertFalse(dir.leave(id, a));
            assertEquals(b, dir.find(id).orElseThrow().session());
            assertEquals(a, old.players().get(id).session());
            assertTrue(dir.leave(id, b));
            assertTrue(dir.snapshot().players().isEmpty());
        }
    }

    @Test
    void olderSnapshotRejected() {
        try (var bus = new EventBus();
            var dir = new LocalPlayers(bus, 4)) {
            var token = UUID.randomUUID();
            var now = Instant.now();
            dir.join(p(token, now));
            assertFalse(dir.update(p(token, now.minusSeconds(1))));
            assertEquals(1, dir.findByName("JUSTIN").size());
        }
    }

    @Test
    void closeSeals() {
        try (var bus = new EventBus();
            var dir = new LocalPlayers(bus, 4)) {
            dir.join(p(UUID.randomUUID(), Instant.now()));
            dir.close();
            assertTrue(dir.snapshot().players().isEmpty());
            assertThrows(
                IllegalStateException.class,
                () -> dir.join(p(UUID.randomUUID(), Instant.now()))
            );
        }
    }

    @Test
    void batchPublishesOneRevisionAndRejectsOldSessions() {
        try (var bus = new EventBus();
            var dir = new LocalPlayers(bus, 4)) {
            var token = UUID.randomUUID();
            var now = Instant.now();
            dir.join(p(token, now));
            var other = new PlayerId(UUID.randomUUID());
            var second = UUID.randomUUID();
            dir.join(
                new PlayerSnapshot(
                    other,
                    second,
                    "Other",
                    Optional.empty(),
                    Optional.empty(),
                    Locale.ROOT,
                    now
                )
            );
            var old = dir.snapshot();
            var events = new ArrayList<LocalPlayers.BatchChanged>();
            bus.subscribe(
                LocalPlayers.BatchChanged.class,
                me.blueslime.meteor.core.api.NamespacedKey.parse("test:players"),
                events::add
            );
            assertEquals(
                2,
                dir.updateBatch(
                    List.of(
                        p(token, now.plusSeconds(1)),
                        new PlayerSnapshot(
                            other,
                            second,
                            "Other2",
                            Optional.empty(),
                            Optional.empty(),
                            Locale.ROOT,
                            now.plusSeconds(1)
                        )
                    )
                )
            );
            assertEquals(old.revision() + 1, dir.snapshot().revision());
            assertEquals(1, events.size());
            assertEquals(2, events.getFirst().changes().size());
            assertEquals(0, dir.updateBatch(List.of(p(UUID.randomUUID(), now.plusSeconds(2)))));
            assertEquals(old.revision() + 1, dir.snapshot().revision());
            var visible = new PlayerQuery(
                Optional.empty(),
                Optional.empty(),
                Optional.of("jus"),
                Optional.of(now),
                10,
                x -> true
            );
            assertEquals(List.of(id), dir.query(visible).stream().map(PlayerSnapshot::id).toList());
        }
    }
}
