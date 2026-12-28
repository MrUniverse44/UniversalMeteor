package me.blueslime.meteor.minecraft.status.api;

import me.blueslime.meteor.text.api.Text;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class StatusFieldsTest {
    @Test
    void legacyDefaultsAndConflictingOptionalPolicy() {
        var s = new StatusSnapshot(
            Text.plain("x"),
            new StatusSnapshot.Version("v", 1),
            Optional.of(new StatusSnapshot.Players(0, 10, List.of())),
            Optional.empty()
        );
        assertEquals(StatusFields.DEFAULT, s.fields());
        assertThrows(IllegalArgumentException.class, () -> s.withFields(StatusFields.PRESERVE));
        var remove = new StatusFields(
            false,
            false,
            false,
            StatusFields.OptionalField.REMOVE,
            StatusFields.OptionalField.REMOVE
        );
        var classic = new StatusCapabilities(
            Set.of(StatusCapabilities.Field.MAX),
            Set.of(StatusCapabilities.RequestField.HOST),
            StatusCapabilities.MissingFieldPolicy.PRESERVE_NATIVE,
            StatusCapabilities.MissingFieldPolicy.PRESERVE_NATIVE,
            true
        );
        assertThrows(IllegalArgumentException.class, () -> remove.validate(classic));
    }
}
