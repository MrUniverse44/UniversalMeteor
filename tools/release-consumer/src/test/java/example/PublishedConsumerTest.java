package example;

import me.blueslime.meteor.examples.*;
import me.blueslime.meteor.core.api.NamespacedKey;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import static org.junit.jupiter.api.Assertions.*;

class PublishedConsumerTest {
    @TempDir
    Path data;

    @Test
    void consumerExecutesFromPublishedArtifacts() throws Exception {
        assertEquals("demo:consumer", NamespacedKey.parse("demo:consumer").toString());
        StorageExample.main(new String[] { data.resolve("storage").toString() });
        MinecraftStatusExample.main(new String[0]);
        ActionPlanExample.main(new String[0]);
        StandaloneMain.main(new String[] { data.resolve("host").toString(), "--smoke" });
        if (Boolean.getBoolean("meteor.check.platform.bundles")) {
            var loader = getClass().getClassLoader();
            for (String name : new String[] {
                "bukkit/core/BukkitCore", "paper/adapter/MeteorPaperPlugin",
                "spigot/adapter/MeteorSpigotPlugin",
                "folia/adapter/MeteorFoliaPlugin",
                "bungeecord/extensions/MeteorBungeePlugin",
                "velocity/extensions/MeteorVelocityPlugin"
            }) {
                assertNotNull(loader.getResource("me/blueslime/meteor/" + name + ".class"), name);
            }
        }
    }
}
