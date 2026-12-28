package me.blueslime.meteor.minecraft.network.runtime;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import me.blueslime.meteor.minecraft.network.api.BackendDirectory.*;
import me.blueslime.meteor.minecraft.model.ServerId;
import me.blueslime.meteor.minecraft.status.api.ServerEndpoint;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.core.events.EventBus;
import java.util.*;
import java.time.*;

class NetworkTest {
    final ServerId id = new ServerId(NamespacedKey.parse("test:lobby"));

    Backend b() {
        return new Backend(id, "Lobby", new ServerEndpoint("localhost", 25565), UUID.randomUUID());
    }

    Observation failed() {
        return new Observation(
            Health.UNREACHABLE,
            Instant.now(),
            Optional.empty(),
            Optional.empty()
        );
    }

    @Test
    void oldIncarnationCannotReappear() {
        try (var bus = new EventBus();
            var n = new LocalNetwork(bus, 4)) {
            var a = b();
            n.register(a);
            var t = n.beginProbe(id).orElseThrow();
            var next = b();
            n.register(next);
            assertFalse(n.unregister(id, a.incarnation()));
            assertFalse(n.completeProbe(t, failed()));
            assertEquals(Health.UNKNOWN, n.find(id).orElseThrow().observation().health());
        }
    }

    @Test
    void latestProbeWinsAndDuplicatesRejected() {
        try (var bus = new EventBus();
            var n = new LocalNetwork(bus, 4)) {
            n.register(b());
            var a = n.beginProbe(id).orElseThrow();
            var latest = n.beginProbe(id).orElseThrow();
            assertFalse(n.completeProbe(a, failed()));
            assertTrue(n.completeProbe(latest, failed()));
            assertFalse(n.completeProbe(latest, failed()));
            assertEquals(Health.UNREACHABLE, n.find(id).orElseThrow().observation().health());
        }
    }
}
