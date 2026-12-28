package me.blueslime.meteor.storage.migration.mongodb;

import com.mongodb.client.MongoClients;
import me.blueslime.meteor.storage.migration.*;
import me.blueslime.meteor.storage.api.*;
import me.blueslime.meteor.serialization.api.*;
import me.blueslime.meteor.core.api.NamespacedKey;
import org.bson.*;
import org.bson.types.Binary;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class MongoLegacySourceTest {
    @Test
    void liveBsonAndSeparateNamingCollection() {
        String uri = System.getenv("METEOR_TEST_MONGO_URI");
        assumeTrue(uri != null, "Dedicated Mongo fixture required");
        try (var client = MongoClients.create(uri)) {
            var db = client.getDatabase(
                "meteor_migration_" + UUID.randomUUID().toString().replace("-", "")
            );
            try {
                var rows = db.getCollection("Account");
                rows.insertOne(
                    new Document("_id", "a")
                        .append("alias", "Player")
                        .append("sequence", 9007199254740993L)
                        .append("binary", new Binary(new byte[] { 0, 1, 2, -1 }))
                );
                var aliases = db.getCollection("Account-StringNaming");
                aliases.insertOne(
                    new Document("_id", "player")
                        .append("extra", "Player")
                        .append("data", new Document("referenced", "a"))
                );
                var snapshot = MongoLegacySource.read(db, "Account", MigrationLimits.DEFAULT);
                var schema = new StorageSchema(
                    NamespacedKey.parse("test:mongo"),
                    1,
                    StorageField.id(Codecs.STRING),
                    List.of(
                        StorageField.required("alias", Codecs.STRING).secondary(),
                        StorageField.required("sequence", Codecs.LONG),
                        StorageField.required("binary", Codecs.STRING)
                    )
                );
                var plan = MigrationPlan.build(
                    snapshot,
                    schema,
                    new MigrationPlan.Mapping(
                        Map.of(),
                        Map.of("binary", LegacyValues::binaryBase64),
                        Map.of(),
                        false
                    ),
                    MigrationLimits.DEFAULT
                );
                assertEquals(
                    9007199254740993L,
                    Codecs.LONG.decode(
                        plan.entries().getFirst().data().get("sequence").orElseThrow()
                    )
                );
                assertEquals(
                    DataValue.string("AAEC/w=="),
                    plan.entries().getFirst().data().get("binary").orElseThrow()
                );
                assertEquals(1, rows.countDocuments());
                assertEquals(1, aliases.countDocuments());
                aliases.insertOne(
                    new Document("_id", "ghost")
                        .append("extra", "Ghost")
                        .append("data", new Document("referenced", "absent"))
                );
                assertThrows(
                    IllegalArgumentException.class,
                    () -> MongoLegacySource.read(db, "Account", MigrationLimits.DEFAULT)
                );
            } finally {
                db.drop();
            }
        }
    }
}
