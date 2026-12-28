package me.blueslime.meteor.minecraft.network.presence.valkey;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.valkey.client.ValkeyClient;
import org.junit.jupiter.api.Test;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.*;

class ValkeyPresenceEpochAuthorityTest {
    @Test
    void actualAtomicCounterFencesCompetingInstances() throws Exception {
        String port = System.getenv("METEOR_TEST_VALKEY_PORT");
        assumeTrue(port != null, "Dedicated Valkey required");
        var cfg = new ValkeyClient.Config(
            "127.0.0.1",
            Integer.parseInt(port),
            null,
            null,
            0,
            false,
            8,
            Duration.ofSeconds(2)
        );
        var node = NamespacedKey.parse("test:proxy");
        String ns = "epoch-test:" + UUID.randomUUID();
        try (var first = ValkeyClient.connect(cfg);
            var second = ValkeyClient.connect(cfg);
            var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var a = new ValkeyPresenceEpochAuthority(first, ns);
            var b = new ValkeyPresenceEpochAuthority(second, ns);
            assertEquals(1, a.acquire(node));
            var values = new ArrayList<Future<Long>>();
            for (int i = 0; i < 64; i++) {
                var selected = i % 2 == 0 ? a : b;
                values.add(executor.submit(() -> selected.acquire(node)));
            }
            var unique = new HashSet<Long>();
            for (var value : values) {
                unique.add(value.get(5, TimeUnit.SECONDS));
            }
            assertEquals(64, unique.size());
            assertTrue(a.current(node, 65));
            assertFalse(b.current(node, 64));
            assertEquals(-1L, first.execute(j -> j.ttl(a.key(node))).longValue());
        }
    }
}
