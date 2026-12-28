package me.blueslime.meteor.minecraft.network.probe;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.core.concurrency.*;
import me.blueslime.meteor.core.events.EventBus;
import me.blueslime.meteor.core.time.*;
import me.blueslime.meteor.minecraft.model.ServerId;
import me.blueslime.meteor.minecraft.network.api.BackendDirectory.*;
import me.blueslime.meteor.minecraft.network.runtime.LocalNetwork;
import me.blueslime.meteor.minecraft.status.api.ServerEndpoint;
import me.blueslime.meteor.minecraft.status.client.StatusClient;
import java.time.*;
import java.net.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(10)
class ProbeLoopTest {
    @Test
    void roundRobinFailureBackoffAndIncarnationFence() throws Exception {
        var owner = NamespacedKey.parse("test:poll");
        try (var bus = new EventBus();
            var network = new LocalNetwork(bus, 8);
            var io = TaskExecutor.io("probes", TaskLimits.of(4, 16));
            var timers = new TimerScheduler("probe", io, new TimerLimits(8, Duration.ofSeconds(2)));
            var client = new StatusClient(io, owner, Duration.ofMillis(500));
            var probe = new NetworkProbe(client, network, 767, 1)) {
            int port;
            String host;
            try (var server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
                port = server.getLocalPort();
                host = server.getInetAddress().getHostAddress();
            }
            var first = new ServerId(NamespacedKey.parse("test:a"));
            var second = new ServerId(NamespacedKey.parse("test:b"));
            network.register(
                new Backend(first, "a", new ServerEndpoint(host, port), UUID.randomUUID())
            );
            network.register(
                new Backend(second, "b", new ServerEndpoint(host, port), UUID.randomUUID())
            );
            var policy = new ProbeLoop.Policy(
                Duration.ofMillis(20),
                Duration.ofMillis(100),
                Duration.ofSeconds(2),
                Duration.ofSeconds(3),
                1
            );
            try (var loop = new ProbeLoop(probe, network, timers, owner, policy)) {
                long deadline = System.nanoTime() + Duration.ofSeconds(3).toNanos();
                while (network.snapshot().backends().values().stream()
                    .anyMatch(
                        e -> e.observation()
                            .health() == me.blueslime.meteor.minecraft.network.api.BackendDirectory.Health.UNKNOWN
                    )) {
                    if (System.nanoTime() - deadline >= 0) {
                        fail("round robin did not probe both servers");
                    }
                    Thread.sleep(10);
                }
                var previous = network.find(first).orElseThrow();
                assertEquals(
                    FailurePhase.CONNECT,
                    previous.observation().failure().orElseThrow().phase()
                );
                assertFalse(previous.observation().failure().orElseThrow().tcpReached());
                assertEquals(
                    Freshness.STALE,
                    previous.observation()
                        .freshness(
                            previous.observation().observedAt().minusSeconds(1),
                            Duration.ofSeconds(1)
                        )
                );
                long admitted = loop.health().admitted();
                Thread.sleep(100);
                assertEquals(admitted, loop.health().admitted());
                network.register(
                    new Backend(first, "a", new ServerEndpoint(host, port), UUID.randomUUID())
                );
                long until = System.nanoTime() + Duration.ofSeconds(1).toNanos();
                while (loop.health().admitted() <= admitted) {
                    if (System.nanoTime() - until >= 0) {
                        fail("replacement inherited stale backoff");
                    }
                    Thread.sleep(10);
                }
            }
        }
    }
}
