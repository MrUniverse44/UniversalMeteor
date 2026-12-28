package example;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import me.blueslime.meteor.implementation.Implements;
import me.blueslime.meteor.implementation.registration.RegistrationData;
import me.blueslime.meteor.color.UniversalColorParser;
import me.blueslime.meteor.utilities.tools.Tools;

class RelocationsTest {
    @Test
    void legacyCoordinatesResolveCanonicalClasses() {
        String id = "published-relocation";
        Implements.setEntry(String.class, id, "ok");
        try {
            assertEquals("ok", Implements.fetch(String.class, id));
        } finally {
            Implements.unregister(RegistrationData.fromData(String.class, id));
        }
        assertEquals("green", UniversalColorParser.stripColor("&agreen"));
        assertEquals(42, Tools.toInteger("42", 0));
    }
}
