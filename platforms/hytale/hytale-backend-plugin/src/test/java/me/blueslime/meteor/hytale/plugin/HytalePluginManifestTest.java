package me.blueslime.meteor.hytale.plugin;

import com.hypixel.hytale.server.core.plugin.*;
import org.junit.jupiter.api.Test;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.io.IOException;
import org.junit.jupiter.api.io.TempDir;
import me.blueslime.meteor.hytale.core.HytaleWorldAccess.Endpoint;
import java.util.Set;
import static org.junit.jupiter.api.Assertions.*;

class HytalePluginManifestTest {
    @Test
    void realEntryHasMatchingManifestAndOfficialConstructor() throws Exception {
        var type = Class.forName(
            "me.blueslime.meteor.hytale.plugin.MeteorHytalePlugin",
            false,
            getClass().getClassLoader()
        );
        assertTrue(JavaPlugin.class.isAssignableFrom(type));
        assertNotNull(type.getConstructor(JavaPluginInit.class));
        try (var input = getClass().getClassLoader().getResourceAsStream("manifest.json")) {
            assertNotNull(input);
            String json = new String(input.readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(json.contains(type.getName()));
            assertTrue(json.contains("\"ServerVersion\": \"0.8.3\""));
        }
    }

    @Test
    void operatorAllowlistIsExplicitAndRejectsMalformedEndpoints(@TempDir Path root)
        throws Exception {
        assertTrue(ReferralAllowlist.read(root).isEmpty());
        Files.writeString(
            root.resolve("referrals.allowlist"),
            "# operator allowed\nLOBBY.example.com:5520\n"
        );
        assertEquals(Set.of(new Endpoint("lobby.example.com", 5520)), ReferralAllowlist.read(root));
        Files.writeString(root.resolve("referrals.allowlist"), "https://unsafe.example:5520\n");
        assertThrows(IOException.class, () -> ReferralAllowlist.read(root));
    }
}
