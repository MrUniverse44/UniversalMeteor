package me.blueslime.meteor.storage.migration.mongodb;

import com.mongodb.client.MongoDatabase;
import me.blueslime.meteor.storage.migration.*;
import org.bson.*;
import org.bson.json.*;
import java.util.*;

/** Read legacy BSON and the physical <class>-StringNaming index from a quiesced backup. */
public final class MongoLegacySource {
    private MongoLegacySource() {}

    private static final JsonWriterSettings EXACT = JsonWriterSettings.builder().outputMode(JsonMode.EXTENDED).build();

    public static LegacySnapshot read(
        MongoDatabase database,
        String actualCollection,
        MigrationLimits limits
    ) {
        Objects.requireNonNull(database);
        if (actualCollection == null || !actualCollection.matches("[A-Za-z0-9_$]{1,128}")) {
            throw new IllegalArgumentException(
                "Specify the literal v3 simple class/collection name"
            );
        }
        var builder = LegacySnapshot.builder(limits);
        try (var cursor = database.getCollection(actualCollection, BsonDocument.class)
            .find()
            .batchSize(128)
            .limit(limits.records() + 1)
            .iterator()) {
            while (cursor.hasNext()) {
                var bson = cursor.next();
                // v3 lookups use eq("_id", String). Other physical ID types need explicit export
                // reconciliation.
                if (!bson.containsKey("_id") || !bson.get("_id").isString()) {
                    throw new IllegalArgumentException(
                        "Non-string physical Mongo ID requires explicit export reconciliation"
                    );
                }
                String id = bson.getString("_id").getValue();
                byte[] bytes = LegacyValues.utf8(bson.toJson(EXACT));
                builder.addJson(id, actualCollection + ":" + id, bytes, false);
            }
        }
        try (var cursor = database.getCollection(actualCollection + "-StringNaming", BsonDocument.class)
            .find()
            .batchSize(128)
            .limit(limits.aliases() + 1)
            .iterator()) {
            while (cursor.hasNext()) {
                var bson = cursor.next();
                if (!bson.keySet().equals(Set.of("_id", "extra", "data"))
                    || !bson.get("_id").isString()
                    || !bson.get("extra").isString()
                    || !bson.get("data").isDocument()) {
                    throw new IllegalArgumentException("Malformed legacy Mongo naming entry");
                }
                var data = bson.getDocument("data");
                if (!data.keySet().equals(Set.of("referenced"))
                    || !data.get("referenced").isString()) {
                    throw new IllegalArgumentException("Malformed legacy Mongo naming reference");
                }
                String normalized = bson.getString("_id").getValue();
                if (!normalized.equals(
                    LegacyValues.normalizedAlias(bson.getString("extra").getValue())
                )) {
                    throw new IllegalArgumentException(
                        "Mongo naming key disagrees with extra name"
                    );
                }
                builder.addAlias(normalized, data.getString("referenced").getValue());
            }
        }
        return builder.build();
    }
}
