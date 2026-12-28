package me.blueslime.meteor.storage.migration.yaml;

import me.blueslime.meteor.storage.migration.*;
import me.blueslime.meteor.storage.api.*;
import me.blueslime.meteor.serialization.api.*;
import me.blueslime.meteor.core.api.NamespacedKey;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class YamlLegacySourceTest {
    @TempDir
    Path folder;

    @Test
    void validatesV3FilenameExtrasAndBinaryEncoding() throws Exception {
        Path file = folder.resolve("account_1.yml");
        String yaml = """
            _id: 'account/1'
            alias: Player
            bytes: '$binary:AAEC/w=='
            _extras: [Player]
            """;
        Files.writeString(file, yaml);
        var snapshot = YamlLegacySource.read(folder, MigrationLimits.DEFAULT);
        assertEquals(Map.of("player", "account/1"), snapshot.aliases());
        var schema = new StorageSchema(
            NamespacedKey.parse("test:yaml"),
            1,
            StorageField.id(Codecs.STRING),
            List.of(
                StorageField.required("alias", Codecs.STRING).secondary(),
                StorageField.required("bytes", Codecs.STRING)
            )
        );
        var plan = MigrationPlan.build(
            snapshot,
            schema,
            new MigrationPlan.Mapping(
                Map.of(),
                Map.of("bytes", LegacyValues::binaryBase64),
                Map.of(),
                false
            ),
            MigrationLimits.DEFAULT
        );
        assertEquals(
            DataValue.string("AAEC/w=="),
            plan.entries().getFirst().data().get("bytes").orElseThrow()
        );
        assertFalse(plan.entries().getFirst().data().values().containsKey("_extras"));
        assertEquals(yaml, Files.readString(file));
        Files.move(file, folder.resolve("wrong.yml"));
        assertThrows(
            java.io.IOException.class,
            () -> YamlLegacySource.read(folder, MigrationLimits.DEFAULT)
        );
    }
}
