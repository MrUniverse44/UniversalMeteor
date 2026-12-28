package me.blueslime.meteor.minecraft.network.probe.host;

import me.blueslime.meteor.core.api.*;
import me.blueslime.meteor.core.logging.*;
import me.blueslime.meteor.minecraft.model.ServerId;
import me.blueslime.meteor.minecraft.network.api.BackendDirectory;
import me.blueslime.meteor.minecraft.network.host.ConfiguredNetwork;
import me.blueslime.meteor.minecraft.network.probe.*;
import me.blueslime.meteor.minecraft.status.api.ServerEndpoint;
import me.blueslime.meteor.platforms.api.*;
import me.blueslime.meteor.platforms.runtime.host.*;
import me.blueslime.meteor.platforms.scheduler.SchedulerLimits;
import me.blueslime.meteor.standalone.scheduler.StandaloneSchedulers;
import java.net.*;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(10)
class ProbeHostTest {
    @TempDir
    Path root;

    @Test
    void explicitHostCompositionAndGracefulRetirement() throws Exception {
        var owner = NamespacedKey.parse("test:host");
        var id = new ServerId(NamespacedKey.parse("test:backend"));
        var descriptor = new PlatformDescriptor(
            MeteorIdentity.of("test:host", "1.0.0"),
            PlatformType.STANDALONE,
            "fixture",
            "1"
        );
        try (var closed = new java.net.ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            int port = closed.getLocalPort();
            String host = closed.getInetAddress().getHostAddress();
            closed.close();
            var feature = ConfiguredNetwork.feature(
                List.of(
                    new ConfiguredNetwork.Endpoint(
                        id,
                        "backend",
                        new ServerEndpoint(host, port)
                    )
                ),
                4
            );
            var builder = PlatformHost.builder(
                descriptor,
                root.resolve("on-demand"),
                new MeteorLogger(owner, LogSink.disabled()),
                io -> StandaloneSchedulers.create(
                    owner,
                    io,
                    SchedulerLimits.of(16, 8)
                )
            )
                .feature(feature)
                .feature(
                    ProbeHostFeature.feature(
                        767,
                        2,
                        Duration.ofMillis(500),
                        Optional.empty(),
                        ConfiguredNetwork.ID
                    )
                );
            try (var runtime = builder.build().start()) {
                var directory = runtime.context().services().require(BackendDirectory.class);
                assertEquals(
                    BackendDirectory.Health.UNKNOWN,
                    directory.find(id).orElseThrow().observation().health()
                );
                assertTrue(
                    runtime.context()
                        .services()
                        .require(NetworkProbe.class)
                        .refresh(id)
                        .toCompletableFuture()
                        .get()
                );
                assertEquals(
                    BackendDirectory.Health.UNREACHABLE,
                    directory.find(id).orElseThrow().observation().health()
                );
            }
            var automatic = PlatformHost.builder(
                descriptor,
                root.resolve("automatic"),
                new MeteorLogger(owner, LogSink.disabled()),
                io -> StandaloneSchedulers.create(
                    owner,
                    io,
                    SchedulerLimits.of(16, 8)
                )
            )
                .feature(feature)
                .feature(
                    ProbeHostFeature.feature(
                        767,
                        2,
                        Duration.ofMillis(500),
                        Optional.of(
                            new ProbeLoop.Policy(
                                Duration.ofMillis(30),
                                Duration.ofMillis(100),
                                Duration.ofMillis(100),
                                Duration.ofSeconds(1),
                                1
                            )
                        ),
                        ConfiguredNetwork.ID
                    )
                );
            try (var runtime = automatic.build().start()) {
                var directory = runtime.context().services().require(BackendDirectory.class);
                long end = System.nanoTime() + Duration.ofSeconds(3).toNanos();
                while (directory.find(id).orElseThrow().observation().health() == BackendDirectory.Health.UNKNOWN) {
                    if (System.nanoTime() - end >= 0) {
                        fail("automatic probe not published");
                    }
                    Thread.sleep(10);
                }
                assertTrue(
                    runtime.context().services().require(ProbeLoop.class).health().admitted() > 0
                );
            }
        }
    }
}
