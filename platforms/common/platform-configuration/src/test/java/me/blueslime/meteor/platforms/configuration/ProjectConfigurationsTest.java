package me.blueslime.meteor.platforms.configuration;

import me.blueslime.meteor.configuration.api.*;
import me.blueslime.meteor.configuration.runtime.FileConfigurationSource;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.platforms.runtime.host.ProjectPaths;
import me.blueslime.meteor.serialization.api.Codecs;
import me.blueslime.meteor.serialization.json.JsonFormat;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.time.Clock;
import static org.junit.jupiter.api.Assertions.*;

class ProjectConfigurationsTest {
    @TempDir
    Path root;

    @Test
    void exclusivePathAndIdPerHostAndRetention() throws Exception {
        var id = NamespacedKey.parse("app:settings");
        var other = NamespacedKey.parse("app:other");
        var key = ConfigKey.defaulted("workers", Codecs.INT, 4);
        var definition = ConfigurationDefinition.values(ConfigurationSchema.of(key));
        var registry = new ProjectConfigurations(new ProjectPaths(root), Clock.systemUTC(), null);
        var file = Path.of("settings.json");
        var handle = registry.open(
            id,
            file,
            definition,
            p -> new FileConfigurationSource(p, new JsonFormat())
        );
        try (registry) {
            assertEquals(ReloadResult.Status.APPLIED, handle.initialize().status());
            assertThrows(
                IllegalArgumentException.class,
                () -> registry.open(id, Path.of("other.json"), definition, p -> null)
            );
            assertThrows(
                IllegalArgumentException.class,
                () -> registry.open(other, file, definition, p -> null)
            );
            Files.writeString(root.resolve(file), "{\"workers\":8}");
            assertEquals(ReloadResult.Status.APPLIED, registry.reloadAll().get(id).status());
            assertEquals(8, handle.snapshot().values().get(key));
            Files.writeString(root.resolve(file), "{\"workers\":\"wrong\"}");
            assertEquals(ReloadResult.Status.REJECTED, registry.reloadAll().get(id).status());
            assertEquals(8, handle.snapshot().values().get(key));
            registry.seal();
            assertThrows(
                IllegalStateException.class,
                () -> registry.open(other, Path.of("other.json"), definition, p -> null)
            );
        }
        assertTrue(handle.current().isEmpty());
    }
}
