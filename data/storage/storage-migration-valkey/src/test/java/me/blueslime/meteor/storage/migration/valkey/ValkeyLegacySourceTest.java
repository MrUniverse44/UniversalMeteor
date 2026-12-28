package me.blueslime.meteor.storage.migration.valkey;

import io.valkey.Jedis;
import me.blueslime.meteor.storage.migration.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class ValkeyLegacySourceTest {
    @Test
    void liveRedisPhysicalKeysValidateNamingAndTtl() {
        String port = System.getenv("METEOR_TEST_VALKEY_PORT");
        assumeTrue(port != null, "Dedicated Valkey fixture required");
        String prefix = "migration-" + UUID.randomUUID();
        String root = prefix + ":Account:",
            ids = prefix + ":ids:Account",
            extra = ids + ":extras:a",
            alias = root + "StringNaming:player";
        try (var client = new Jedis("127.0.0.1", Integer.parseInt(port))) {
            try {
                client.set(root + "a", "{\"_id\":\"a\",\"alias\":\"Player\"}");
                client.sadd(ids, "a");
                client.sadd(extra, "player");
                client.set(alias, "a");
                var snapshot = ValkeyLegacySource.read(client, prefix, "Account", MigrationLimits.DEFAULT);
                assertEquals(1, snapshot.rows().size());
                assertEquals(Map.of("player", "a"), snapshot.aliases());
                client.expire(root + "a", 60);
                assertThrows(
                    IllegalArgumentException.class,
                    () -> ValkeyLegacySource.read(
                        client,
                        prefix,
                        "Account",
                        MigrationLimits.DEFAULT
                    )
                );
                client.persist(root + "a");
                client.set(root + "orphan", "{}");
                assertThrows(
                    IllegalArgumentException.class,
                    () -> ValkeyLegacySource.read(
                        client,
                        prefix,
                        "Account",
                        MigrationLimits.DEFAULT
                    )
                );
            } finally {
                client.del(root + "a", root + "orphan", ids, extra, alias);
            }
        }
    }
}
