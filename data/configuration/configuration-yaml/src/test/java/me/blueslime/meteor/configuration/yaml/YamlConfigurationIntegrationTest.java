package me.blueslime.meteor.configuration.yaml;

import me.blueslime.meteor.configuration.api.*;
import me.blueslime.meteor.configuration.runtime.*;
import me.blueslime.meteor.serialization.api.*;
import me.blueslime.meteor.serialization.json.JsonFormat;
import me.blueslime.meteor.core.api.NamespacedKey;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static me.blueslime.meteor.configuration.api.ReloadResult.Status.*;

class YamlConfigurationIntegrationTest {
    @TempDir
    Path root;
    static final ConfigKey<Integer> PLAYERS = ConfigKey.defaulted("server.max-players", Codecs.INT, 100)
        .check(n -> n > 0, "max players must be positive");
    static final ConfigKey<List<String>> LINES = ConfigKey
        .defaulted("motds", Codecs.list(Codecs.STRING), List.of("Welcome!"));

    record Settings(
        int maxPlayers,
        List<String> lines
    ) {}

    static final ConfigurationDefinition<Settings> DEFINITION = new ConfigurationDefinition<>(
        ConfigurationSchema.of(PLAYERS, LINES),
        values -> new Settings(values.get(PLAYERS), values.get(LINES))
    );
    static final NamespacedKey ID = NamespacedKey.parse("pixelmotd:settings");

    @Test
    void actualFileInitializationReloadRollbackAndSave() throws Exception {
        var path = root.resolve("plugins/PixelMOTD/config.yml");
        try (var config = new ConfigurationHandle<>(ID, YamlFiles.source(path), DEFINITION)) {
            assertEquals(APPLIED, config.initialize().status());
            assertTrue(Files.isRegularFile(path));
            assertEquals(new Settings(100, List.of("Welcome!")), config.snapshot().value());
            String edited = """
                # This comment belongs to the admin.
                server:
                  max-players: 300
                motds:
                  - "Welcome to SuitMC"
                  - "Second line"
                custom: "unknown retained"
                """;
            Files.writeString(path, edited);
            assertEquals(APPLIED, config.reload().status());
            assertEquals(
                edited,
                Files.readString(path),
                "reload must not rewrite user comments or unknown keys"
            );
            var good = config.snapshot();
            assertEquals(
                new Settings(300, List.of("Welcome to SuitMC", "Second line")),
                good.value()
            );
            Files.writeString(path, "server: [broken");
            assertEquals(REJECTED, config.reload().status());
            assertSame(good, config.snapshot());
            assertEquals("server: [broken", Files.readString(path));
            Files.writeString(path, "server: {max-players: -1}");
            assertEquals(REJECTED, config.reload().status());
            assertSame(good, config.snapshot());
            var replacement = ConfigTree.set(good.values().document(), PLAYERS.path(), DataValue.number(400));
            assertEquals(APPLIED, config.replace(replacement).status());
            assertEquals(replacement, YamlFiles.source(path).read().orElseThrow());
            assertEquals(
                "unknown retained",
                Codecs.STRING.decode(replacement.get("custom").orElseThrow())
            );
            assertEquals(3, config.snapshot().revision());
            Files.delete(path);
            assertEquals(REJECTED, config.reload().status());
            assertFalse(Files.exists(path));
        }
        try (var files = Files.list(path.getParent())) {
            assertTrue(
                files.noneMatch(p -> p.getFileName().toString().startsWith(".meteor-config-"))
            );
        }
    }

    @Test
    void boundedUtf8BomAndMalformedBytes() throws Exception {
        var path = root.resolve("bom.yml");
        Files.writeString(path, "\uFEFFserver: {max-players: 12}");
        assertEquals(
            DataValue.number(12),
            ConfigTree.find(YamlFiles.source(path).read().orElseThrow(), PLAYERS.path())
                .orElseThrow()
        );
        Files.write(path, new byte[] { (byte) 0xC3, (byte) 0x28 });
        assertThrows(java.io.IOException.class, () -> YamlFiles.source(path).read());
        Files.writeString(path, "a: " + "x".repeat(50));
        assertThrows(
            SerializationException.class,
            () -> YamlFiles.source(path, SerializationLimits.DEFAULT, 16).read()
        );
    }

    @Test
    void createDoesNotClobberAndInvalidSaveDoesNotAlterFile() throws Exception {
        var path = root.resolve("config.yml");
        var source = YamlFiles.source(path);
        var original = DataValue.object(Map.of("a", DataValue.string("first")));
        assertTrue(source.create(original));
        assertFalse(source.create(DataValue.object(Map.of("b", DataValue.bool(true)))));
        assertEquals(original, source.read().orElseThrow());
        var tiny = YamlFiles.source(path, new SerializationLimits(16, 2, 3, 8), 16);
        assertThrows(
            SerializationException.class,
            () -> tiny.replace(
                DataValue.object(Map.of("a", DataValue.string("x".repeat(20))))
            )
        );
        assertEquals(original, source.read().orElseThrow());
    }

    @Test
    void directoriesAndSymbolicLinksAreNotConfigurationFiles() throws Exception {
        var directory = root.resolve("directory.yml");
        Files.createDirectory(directory);
        assertThrows(java.io.IOException.class, () -> YamlFiles.source(directory).read());
        var target = root.resolve("real.yml");
        Files.writeString(target, "value: 1");
        var link = root.resolve("link.yml");
        try {
            Files.createSymbolicLink(link, target.getFileName());
        } catch (java.io.IOException
            | UnsupportedOperationException
            | SecurityException unavailable) {
            // Windows without symlink privileges: directory case above still runs.
            return;
        }
        var source = YamlFiles.source(link);
        assertThrows(java.io.IOException.class, source::read);
        assertThrows(java.io.IOException.class, () -> source.replace(DataValue.object()));
        assertEquals("value: 1", Files.readString(target));
    }

    @Test
    void sameRuntimeWorksWithJsonWithoutYamlDependencyInContracts() throws Exception {
        var path = root.resolve("config.json");
        var source = new FileConfigurationSource(
            path,
            new JsonFormat(SerializationLimits.DEFAULT, true)
        );
        try (var config = new ConfigurationHandle<>(ID, source, DEFINITION)) {
            assertEquals(APPLIED, config.initialize().status());
            Files.writeString(path, "{\"server\":{\"max-players\":222},\"motds\":[\"JSON\"]}");
            assertEquals(APPLIED, config.reload().status());
            assertEquals(new Settings(222, List.of("JSON")), config.snapshot().value());
        }
    }
}
