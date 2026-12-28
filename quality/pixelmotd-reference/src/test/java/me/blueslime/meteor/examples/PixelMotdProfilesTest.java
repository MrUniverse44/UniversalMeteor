package me.blueslime.meteor.examples;

import me.blueslime.meteor.configuration.api.*;
import me.blueslime.meteor.configuration.yaml.YamlFormat;
import me.blueslime.meteor.core.api.*;
import me.blueslime.meteor.core.events.EventBus;
import me.blueslime.meteor.minecraft.model.PlayerId;
import me.blueslime.meteor.minecraft.network.messaging.*;
import me.blueslime.meteor.minecraft.players.api.PlayerSnapshot;
import me.blueslime.meteor.minecraft.players.runtime.LocalPlayers;
import me.blueslime.meteor.minecraft.status.api.*;
import me.blueslime.meteor.minecraft.status.runtime.StatusRouter;
import java.time.*;
import java.nio.file.Path;
import java.nio.file.Files;
import java.util.concurrent.TimeUnit;
import me.blueslime.meteor.core.logging.*;
import me.blueslime.meteor.minecraft.players.api.PlayerDirectory;
import me.blueslime.meteor.platforms.api.*;
import me.blueslime.meteor.platforms.api.scheduler.*;
import me.blueslime.meteor.platforms.configuration.*;
import me.blueslime.meteor.platforms.runtime.host.*;
import me.blueslime.meteor.platforms.scheduler.SchedulerLimits;
import me.blueslime.meteor.standalone.scheduler.StandaloneSchedulers;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.Timeout;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PixelMotdProfilesTest {
    @Test
    void profilesPresenceDedupKnownZeroAndLocalFallback() throws Exception {
        var contents = PixelMotdFeature.class.getClassLoader().getResourceAsStream("pixelmotd.yml");
        assertNotNull(contents);
        var text = new String(contents.readAllBytes(), StandardCharsets.UTF_8);
        contents.close();
        var profiles = PixelMotdProfiles.compile(new ConfigSection(new YamlFormat().decodeObject(text)));
        var clock = new AtomicLong();
        var cluster = new PresenceDirectory(
            8,
            100,
            Duration.ofSeconds(10),
            Duration.ofMinutes(20),
            clock::get
        );
        try (var events = new EventBus();
            var local = new LocalPlayers(events, 100);
            var router = new StatusRouter<String>(s -> s.description().plain(), clock::get)) {
            var player = new PlayerId(UUID.randomUUID());
            local.join(
                new PlayerSnapshot(
                    player,
                    UUID.randomUUID(),
                    "Local",
                    Optional.empty(),
                    Optional.empty(),
                    Locale.ROOT,
                    Instant.now()
                )
            );
            var nodeA = NamespacedKey.parse("test:proxy");
            var nodeB = NamespacedKey.parse("test:backend");
            var generationA = UUID.randomUUID();
            var generationB = UUID.randomUUID();
            var row = new PresenceHeartbeat.PlayerPresence(player, "Local", Optional.empty());
            assertTrue(
                cluster.receive(
                    nodeA,
                    new PresenceHeartbeat(
                        nodeA,
                        generationA,
                        1,
                        1,
                        PresenceHeartbeat.Role.PROXY,
                        true,
                        Duration.ofSeconds(2),
                        List.of(row),
                        List.of()
                    )
                )
            );
            assertTrue(
                cluster.receive(
                    nodeB,
                    new PresenceHeartbeat(
                        nodeB,
                        generationB,
                        1,
                        1,
                        PresenceHeartbeat.Role.BACKEND,
                        true,
                        Duration.ofSeconds(2),
                        List.of(row),
                        List.of()
                    )
                )
            );
            var request = new StatusRequest("play.example.test", OptionalInt.of(767), Optional.empty());
            router.replace(profiles.render(local.snapshot(), population(cluster.snapshot())));
            var response = router.select(request).orElseThrow();
            assertEquals(1, response.snapshot().players().orElseThrow().online());
            assertTrue(response.nativePresentation().contains("Population: network"));
            assertEquals("Meteor modern", response.snapshot().version().name());
            assertEquals(
                "Meteor",
                router.select(StatusRequest.unknown())
                    .orElseThrow()
                    .snapshot()
                    .version()
                    .name()
            );
            assertTrue(
                cluster.receive(
                    nodeA,
                    new PresenceHeartbeat(
                        nodeA,
                        generationA,
                        1,
                        2,
                        PresenceHeartbeat.Role.PROXY,
                        true,
                        Duration.ofSeconds(2),
                        List.of(),
                        List.of()
                    )
                )
            );
            assertTrue(
                cluster.receive(
                    nodeB,
                    new PresenceHeartbeat(
                        nodeB,
                        generationB,
                        1,
                        2,
                        PresenceHeartbeat.Role.BACKEND,
                        true,
                        Duration.ofSeconds(2),
                        List.of(),
                        List.of()
                    )
                )
            );
            router.replace(profiles.render(local.snapshot(), population(cluster.snapshot())));
            assertEquals(
                0,
                router.select(request)
                    .orElseThrow()
                    .snapshot()
                    .players()
                    .orElseThrow()
                    .online()
            );
            clock.set(Duration.ofSeconds(15).toNanos());
            cluster.sweep();
            router.replace(profiles.render(local.snapshot(), population(cluster.snapshot())));
            assertEquals(
                1,
                router.select(request)
                    .orElseThrow()
                    .snapshot()
                    .players()
                    .orElseThrow()
                    .online()
            );
            assertTrue(
                router.select(request)
                    .orElseThrow()
                    .nativePresentation()
                    .contains("Population: local")
            );
        }
    }

    private static Optional<PixelMotdProfiles.ClusterPopulation> population(
        PresenceDirectory.View view
    ) {
        if (view.freshNodes() == 0) {
            return Optional.empty();
        }
        var sample = view.players().values().stream()
            .limit(256)
            .map(v -> new StatusSnapshot.Sample(v.selected().id(), v.selected().name()))
            .toList();
        return Optional.of(new PixelMotdProfiles.ClusterPopulation(view.uniqueOnline(), sample));
    }

    @Test
    @Timeout(10)
    void mountsConsumerFeatureOnHostAndReloads(@TempDir Path root) throws Exception {
        var owner = NamespacedKey.parse("test:host");
        var playerFeature = NamespacedKey.parse("test:players");
        var statusFeature = NamespacedKey.parse("test:status");
        var players = new AtomicLong();
        var router = new StatusRouter<String>(s -> s.description().plain());
        var local = HostFeature.of(
            playerFeature,
            ctx -> new HostFeature.Session() {
                final LocalPlayers directory = new LocalPlayers(ctx.events(), 100);

                public void start() {
                    ctx.services().register(PlayerDirectory.class, directory);
                    directory.join(
                        new PlayerSnapshot(
                            new PlayerId(UUID.randomUUID()),
                            UUID.randomUUID(),
                            "Local",
                            Optional.empty(),
                            Optional.empty(),
                            Locale.ROOT,
                            Instant.now()
                        )
                    );
                }

                public void close() {
                    directory.close();
                }
            }
        );
        var status = HostFeature.of(
            statusFeature,
            ctx -> new HostFeature.Session() {
                public void start() {
                    ctx.services()
                        .register(
                            StatusPublisher.class,
                            rules -> {
                                assertTrue(
                                    ctx.scheduler()
                                        .isOn(
                                            ExecutionTarget
                                                .global()
                                        )
                                );
                                players.incrementAndGet();
                                return router.replace(rules);
                            }
                        );
                }

                public void close() {
                    router.close();
                }
            }
        );
        var descriptor = new PlatformDescriptor(
            MeteorIdentity.of("test:host", "1.0.0"),
            PlatformType.STANDALONE,
            "fixture",
            "1"
        );
        var logger = new MeteorLogger(owner, LogSink.disabled());
        var request = new StatusRequest("play.example.test", OptionalInt.of(767), Optional.empty());
        try (var host = PlatformHost.builder(
            descriptor,
            root,
            logger,
            io -> StandaloneSchedulers.create(
                owner,
                io,
                new SchedulerLimits(32, 16, Duration.ofSeconds(2))
            )
        )
            .feature(local)
            .feature(status)
            .feature(ProjectConfigurations.feature())
            .feature(
                PixelMotdFeature.feature(
                    Duration.ofMillis(20),
                    ExecutionTarget.global(),
                    playerFeature,
                    statusFeature
                )
            )
            .build()
            .start()) {
            await(() -> router.select(request).isPresent());
            var path = root.resolve("pixelmotd.yml");
            var current = Files.readString(path);
            assertTrue(current.contains("# Consumer-owned"));
            assertTrue(router.select(request).orElseThrow().nativePresentation().contains("1/250"));
            Files.writeString(path, current.replace("Meteor Network", "Reloaded"));
            assertEquals(
                ReloadResult.Status.APPLIED,
                host.context()
                    .services()
                    .require(ProjectConfigurations.class)
                    .reloadAll()
                    .get(PixelMotdFeature.CONFIG)
                    .status()
            );
            await(
                () -> router.select(request)
                    .orElseThrow()
                    .nativePresentation()
                    .contains("Reloaded")
            );
        }
        long after = players.get();
        Thread.sleep(50);
        assertEquals(after, players.get());
        assertTrue(router.select(request).isEmpty());
    }

    private static void await(java.util.function.BooleanSupplier ready) throws Exception {
        long start = System.nanoTime();
        while (!ready.getAsBoolean()) {
            if (System.nanoTime() - start > TimeUnit.SECONDS.toNanos(3)) {
                fail("Not published");
            }
            Thread.sleep(5);
        }
    }
}
