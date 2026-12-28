package me.blueslime.meteor.minecraft.transfer.runtime;

import java.io.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LegacyProxyConnectTest {
    @Test
    void standardConnectPayloadAndExactBackendName() throws Exception {
        try (var input = new DataInputStream(
            new ByteArrayInputStream(LegacyProxyConnect.payload("Arcade-01"))
        )) {
            assertEquals("Connect", input.readUTF());
            assertEquals("Arcade-01", input.readUTF());
            assertEquals(-1, input.read());
        }
        assertThrows(IllegalArgumentException.class, () -> LegacyProxyConnect.payload(" "));
        assertThrows(IllegalArgumentException.class, () -> LegacyProxyConnect.payload("bad\nname"));
    }
}
