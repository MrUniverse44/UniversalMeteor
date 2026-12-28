package me.blueslime.meteor.velocity.extensions;

import org.junit.jupiter.api.Test;
import java.nio.charset.StandardCharsets;
import static org.junit.jupiter.api.Assertions.*;

class VelocityManifestTest {
    @Test
    void manifestPointsToNativeBootstrap() throws Exception {
        try (var stream = getClass().getResourceAsStream("/velocity-plugin.json")) {
            assertNotNull(stream);
            var json = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(json.contains(MeteorVelocityPlugin.class.getName()));
            assertTrue(json.contains("universalmeteor"));
        }
        assertNotNull(
            MeteorVelocityPlugin.class.getConstructor(
                com.velocitypowered.api.proxy.ProxyServer.class,
                org.slf4j.Logger.class,
                java.nio.file.Path.class
            )
        );
    }
}
