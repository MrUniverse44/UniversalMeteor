package me.blueslime.meteor.bukkit.packetevents.status;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import com.google.gson.*;
import me.blueslime.meteor.minecraft.status.api.*;
import me.blueslime.meteor.text.api.Text;
import java.util.*;

class PacketEventsStatusTest {
    @Test
    void protocolPreservedAndOriginalUntouched() throws Exception {
        var original = JsonParser.parseString(
            "{\"version\":{\"name\":\"old\",\"protocol\":767},\"custom\":true,\"players\":{\"online\":1}}"
        )
            .getAsJsonObject();
        var prepared = PacketEventsStatus.prepare(
            new StatusSnapshot(
                Text.plain("new"),
                new StatusSnapshot.Version("Meteor", -1),
                Optional.empty(),
                Optional.empty()
            )
        );
        var result = PacketEventsStatus.merge(original, prepared, false);
        assertEquals(767, result.getAsJsonObject("version").get("protocol").getAsInt());
        assertTrue(result.get("custom").getAsBoolean());
        assertFalse(result.has("players"));
        assertTrue(original.has("players"));
        assertEquals(
            -1,
            PacketEventsStatus.merge(original, prepared, true)
                .getAsJsonObject("version")
                .get("protocol")
                .getAsInt()
        );
    }

    @Test
    void explicitPatchPreservesOriginalFieldsAndCanRemove() throws Exception {
        var original = JsonParser.parseString(
            "{\"version\":{\"name\":\"old\",\"protocol\":767,\"custom\":1},\"description\":\"old\",\"players\":{\"online\":1},\"favicon\":\"old\",\"custom\":true}"
        )
            .getAsJsonObject();
        var snapshot = new StatusSnapshot(
            Text.plain("new"),
            new StatusSnapshot.Version("new", 123),
            Optional.empty(),
            Optional.empty()
        );
        var prepared = PacketEventsStatus.prepare(snapshot);
        var keep = new StatusFields(
            false,
            false,
            false,
            StatusFields.OptionalField.PRESERVE,
            StatusFields.OptionalField.PRESERVE
        );
        assertEquals(original, PacketEventsStatus.merge(original, prepared, true, keep));
        var nameOnly = new StatusFields(
            false,
            true,
            false,
            StatusFields.OptionalField.REMOVE,
            StatusFields.OptionalField.PRESERVE
        );
        var result = PacketEventsStatus.merge(original, prepared, true, nameOnly);
        assertEquals("new", result.getAsJsonObject("version").get("name").getAsString());
        assertEquals(767, result.getAsJsonObject("version").get("protocol").getAsInt());
        assertEquals(1, result.getAsJsonObject("version").get("custom").getAsInt());
        assertFalse(result.has("players"));
        assertEquals("old", result.get("favicon").getAsString());
        assertEquals("old", result.get("description").getAsString());
        assertTrue(original.has("players"));
    }
}
