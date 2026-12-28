package me.blueslime.meteor.quality.integration;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.core.concurrency.*;
import me.blueslime.meteor.core.time.*;
import me.blueslime.meteor.messaging.runtime.*;
import me.blueslime.meteor.messaging.valkey.ValkeyTransport;
import me.blueslime.meteor.valkey.client.ValkeyClient;
import me.blueslime.meteor.minecraft.model.*;
import me.blueslime.meteor.minecraft.network.messaging.*;
import me.blueslime.meteor.minecraft.players.api.*;
import me.blueslime.meteor.testkit.Await;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.*;
import java.time.*;
import java.util.*;

class DistributedLiveIT {
    @Test
    void actualValkeyMultipleNodesAndExpiry() throws Exception {
        String port = System.getenv("METEOR_TEST_VALKEY_PORT");
        assumeTrue(port != null, "Dedicated Valkey fixture required");
        var config = new ValkeyClient.Config(
            "127.0.0.1",
            Integer.parseInt(port),
            null,
            null,
            0,
            false,
            4,
            Duration.ofSeconds(3)
        );
        String ns = "test-presence-" + UUID.randomUUID();
        var a = NamespacedKey.parse("test:proxy");
        var b = NamespacedKey.parse("test:backend");
        var id = new PlayerId(UUID.randomUUID());
        PlayerDirectory local = () -> new PlayerDirectory.View(
            1,
            Map.of(
                id,
                new PlayerSnapshot(
                    id,
                    UUID.randomUUID(),
                    "player",
                    Optional.of(new ServerId(b)),
                    Optional.empty(),
                    Locale.ROOT,
                    Instant.now()
                )
            )
        );
        var da = new PresenceDirectory(8, 100, Duration.ofMillis(400), Duration.ofMinutes(12));
        var db = new PresenceDirectory(8, 100, Duration.ofMillis(400), Duration.ofMinutes(12));
        try (var io = TaskExecutor.io("presence-test", TaskLimits.of(4, 32));
            var timers = new TimerScheduler("presence", io, TimerLimits.of(64));
            var busA = MessagingRuntime.open(
                a,
                ValkeyTransport.connect(config, ns, Duration.ofSeconds(5)),
                MessagingLimits.defaults()
            );
            var pa = new DistributedPresence(
                busA,
                timers,
                da,
                local,
                Optional.empty(),
                PresenceHeartbeat.Role.PROXY,
                Optional.empty(),
                Duration.ofMillis(150),
                Duration.ofMillis(600)
            )) {
            try (var busB = MessagingRuntime.open(
                b,
                ValkeyTransport.connect(config, ns, Duration.ofSeconds(5)),
                MessagingLimits.defaults()
            );
                var pb = new DistributedPresence(
                    busB,
                    timers,
                    db,
                    local,
                    Optional.empty(),
                    PresenceHeartbeat.Role.BACKEND,
                    Optional.of(new ServerId(b)),
                    Duration.ofMillis(150),
                    Duration.ofMillis(600)
                )) {
                Await.until(
                    Duration.ofSeconds(5),
                    () -> da.snapshot().freshNodes() == 2 && db.snapshot().freshNodes() == 2
                );
                assertEquals(1, da.snapshot().uniqueOnline());
                assertEquals(1, da.snapshot().backendCounts().get(new ServerId(b)));
            }
            Await.until(
                Duration.ofSeconds(5),
                () -> da.snapshot().nodes().get(b).state() != PresenceDirectory.State.FRESH
            );
            assertEquals(1, da.snapshot().uniqueOnline());
        }
    }
}
