package me.blueslime.meteor.minecraft.network.probe;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import me.blueslime.meteor.minecraft.network.api.BackendDirectory.*;
import me.blueslime.meteor.minecraft.network.runtime.LocalNetwork;
import me.blueslime.meteor.minecraft.status.api.ServerEndpoint;
import me.blueslime.meteor.minecraft.status.client.StatusClient;
import me.blueslime.meteor.minecraft.model.ServerId;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.core.events.EventBus;
import me.blueslime.meteor.core.concurrency.*;
import java.net.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;

class NetworkProbeTest {
    @Test
    void unavailableBackendAndTtl() throws Exception {
        try (var bus = new EventBus();
            var network = new LocalNetwork(bus, 8);
            var io = TaskExecutor.io("probe", TaskLimits.of(1, 4));
            var client = new StatusClient(
                io,
                NamespacedKey.parse("test:probe"),
                Duration.ofSeconds(1)
            );
            var probe = new NetworkProbe(client, network, 767, 4)) {
            int port;
            String host;
            try (var listener = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
                port = listener.getLocalPort();
                host = listener.getInetAddress().getHostAddress();
            }
            var id = new ServerId(NamespacedKey.parse("test:offline"));
            network.register(
                new Backend(id, "offline", new ServerEndpoint(host, port), UUID.randomUUID())
            );
            assertTrue(probe.refresh(id).toCompletableFuture().get(3, TimeUnit.SECONDS));
            assertEquals(Health.UNREACHABLE, network.find(id).orElseThrow().observation().health());
            long rev = network.snapshot().revision();
            assertFalse(
                probe.refreshIfStale(id, Duration.ofMinutes(5)).toCompletableFuture().get()
            );
            assertEquals(rev, network.snapshot().revision());
            assertTrue(probe.awaitIdle(Duration.ofSeconds(1)));
        }
    }
}
