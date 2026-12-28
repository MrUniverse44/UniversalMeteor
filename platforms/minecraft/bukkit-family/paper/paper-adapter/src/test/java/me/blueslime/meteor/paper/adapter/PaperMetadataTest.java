package me.blueslime.meteor.paper.adapter;

import org.junit.jupiter.api.Test;
import java.nio.charset.StandardCharsets;
import static org.junit.jupiter.api.Assertions.*;

class PaperMetadataTest {
    @Test
    void manifestProvidesRealBootstrapAndRejectsFolia() {
        try (var input = getClass().getResourceAsStream("/plugin.yml")) {
            assertNotNull(input);
            var yaml = new String(input.readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(yaml.contains(MeteorPaperPlugin.class.getName()));
            assertTrue(yaml.contains("folia-supported: false"));
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }
}
