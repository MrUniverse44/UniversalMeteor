package me.blueslime.meteor.configuration.yaml;

import me.blueslime.meteor.configuration.api.*;
import me.blueslime.meteor.configuration.runtime.*;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.serialization.api.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import static org.junit.jupiter.api.Assertions.*;

class CommentedYamlTest {
    @TempDir
    Path root;

    @Test
    void keepsCommentsAcrossValidatedAtomicEdit() throws Exception {
        var path = root.resolve("config.yml");
        var original = "# header\nsettings:\n  # choose a port\n  port: 25565 # inline port\n  title: hello\n";
        Files.writeString(path, original);
        var key = ConfigKey.required("settings.port", Codecs.INT).check(n -> n > 0, "positive port");
        var definition = ConfigurationDefinition.values(ConfigurationSchema.of(key));
        try (var handle = new ConfigurationHandle<>(
            NamespacedKey.parse("test:config"),
            YamlFiles.commentedSource(path),
            definition
        )) {
            assertEquals(ReloadResult.Status.APPLIED, handle.initialize().status());
            assertEquals(ReloadResult.Status.UNCHANGED, handle.update(x -> x).status());
            assertEquals(original, Files.readString(path));
            assertEquals(
                ReloadResult.Status.REJECTED,
                handle.update(x -> ConfigTree.set(x, key.path(), DataValue.number(-1)))
                    .status()
            );
            assertEquals(original, Files.readString(path));
            assertEquals(
                ReloadResult.Status.APPLIED,
                handle.update(x -> ConfigTree.set(x, key.path(), DataValue.number(25566)))
                    .status()
            );
            var result = Files.readString(path);
            assertTrue(result.contains("# header"), result);
            assertTrue(result.contains("# choose a port"), result);
            assertTrue(result.contains("# inline port"), result);
            assertEquals(25566, handle.snapshot().values().get(key));
            assertEquals(
                handle.snapshot().values().document(),
                new YamlFormat().decodeObject(result)
            );
        }
    }

    @Test
    void rejectsMalformedReplacedDocumentWithoutWriting() throws Exception {
        var path = root.resolve("broken.yml");
        var broken = "foo: &anchor x\nbar: *anchor\n";
        Files.writeString(path, broken);
        assertThrows(
            SerializationException.class,
            () -> YamlFiles.commentedSource(path).replace(DataValue.object())
        );
        assertEquals(broken, Files.readString(path));
    }

    @Test
    void readsAndChangesBlockCommentsByLiteralPath() {
        var format = new YamlFormat();
        var original = "settings:\n  # old comment\n  port: 25565\n";
        var path = ConfigPath.parse("settings.port");
        assertEquals(java.util.List.of("old comment"), format.blockComments(original).get(path));
        var changed = format.encodePreservingComments(
            format.decodeObject(original),
            original,
            java.util.Map.of(path, java.util.List.of("new line one", "new line two"))
        );
        assertEquals(
            java.util.List.of("new line one", "new line two"),
            format.blockComments(changed).get(path)
        );
        assertEquals(format.decodeObject(original), format.decodeObject(changed));
    }
}
