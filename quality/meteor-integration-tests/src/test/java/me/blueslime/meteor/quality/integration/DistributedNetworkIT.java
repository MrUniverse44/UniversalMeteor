package me.blueslime.meteor.quality.integration;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.core.concurrency.*;
import me.blueslime.meteor.core.time.*;
import me.blueslime.meteor.messaging.runtime.*;
import me.blueslime.meteor.minecraft.model.*;
import me.blueslime.meteor.minecraft.network.messaging.*;
import me.blueslime.meteor.minecraft.players.api.*;
import me.blueslime.meteor.testkit.*;
import org.junit.jupiter.api.Test;
import java.time.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class DistributedNetworkIT {
    @Test
    void replicatedPresenceDuringPartition() throws Exception {
        var aId = NamespacedKey.parse("test:a");
        var bId = NamespacedKey.parse("test:b");
        var id = new PlayerId(UUID.randomUUID());
        var p = new PlayerSnapshot(
            id,
            UUID.randomUUID(),
            "player",
            Optional.of(new ServerId(aId)),
            Optional.empty(),
            Locale.ROOT,
            Instant.now()
        );
        PlayerDirectory local = () -> new PlayerDirectory.View(1, Map.of(id, p));
        var da = new PresenceDirectory(8, 100, Duration.ofMillis(400), Duration.ofMinutes(12));
        var db = new PresenceDirectory(8, 100, Duration.ofMillis(400), Duration.ofMinutes(12));
        try (var broker = new InMemoryBroker();
            var a = MessagingRuntime.open(
                aId,
                broker.endpoint("a"),
                MessagingLimits.defaults()
            );
            var b = MessagingRuntime.open(
                bId,
                broker.endpoint("b"),
                MessagingLimits.defaults()
            );
            var io = TaskExecutor.io("presence", TaskLimits.of(4, 32));
            var timers = new TimerScheduler("presence", io, TimerLimits.of(32));
            var sa = new DistributedPresence(
                a,
                timers,
                da,
                local,
                Optional.empty(),
                PresenceHeartbeat.Role.PROXY,
                Optional.empty(),
                Duration.ofMillis(100),
                Duration.ofMillis(400)
            );
            var sb = new DistributedPresence(
                b,
                timers,
                db,
                local,
                Optional.empty(),
                PresenceHeartbeat.Role.PROXY,
                Optional.empty(),
                Duration.ofMillis(100),
                Duration.ofMillis(400)
            )) {
            Await.until(
                Duration.ofSeconds(3),
                () -> da.snapshot().freshNodes() == 2 && db.snapshot().freshNodes() == 2
            );
            assertEquals(1, da.snapshot().uniqueOnline());
            broker.partition("b", true);
            Await.until(
                Duration.ofSeconds(3),
                () -> da.snapshot().nodes().get(bId).state() != PresenceDirectory.State.FRESH
            );
            assertEquals(1, da.snapshot().uniqueOnline());
            broker.partition("b", false);
            Await.until(Duration.ofSeconds(3), () -> da.snapshot().freshNodes() == 2);
            assertEquals(1, da.snapshot().uniqueOnline());
        }
    }
}
