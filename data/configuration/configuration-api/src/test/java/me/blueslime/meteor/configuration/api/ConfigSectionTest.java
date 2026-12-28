package me.blueslime.meteor.configuration.api;

import me.blueslime.meteor.serialization.api.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class ConfigSectionTest {
    @Test
    void typedReadsDefaultsSectionsAndImmutableEdits() {
        var section = ConfigSection.empty()
            .with("settings.enabled", Codecs.BOOLEAN, true)
            .with("settings.count", Codecs.INT, 12)
            .with("items", Codecs.list(Codecs.STRING), List.of("a", "b"))
            .with(ConfigPath.of("literal.dot"), DataValue.string("literal"));
        assertTrue(section.bool("settings.enabled", false));
        assertEquals(12, section.section("settings").orElseThrow().integer("count", -1));
        assertEquals(List.of("a", "b"), section.list("items", Codecs.STRING));
        assertEquals("missing", section.string("absent", "missing"));
        assertTrue(section.paths().contains(ConfigPath.of("literal.dot")));
        assertThrows(ConfigurationValidationException.class, () -> section.integer("items", 0));
        assertThrows(
            ConfigurationValidationException.class,
            () -> section.with("items.bad", DataValue.nil())
        );
        var edited = section.without("settings.count");
        assertFalse(edited.contains("settings.count"));
        assertTrue(section.contains("settings.count"));
        assertEquals(42, edited.integer("settings.count", 42));
    }
}
