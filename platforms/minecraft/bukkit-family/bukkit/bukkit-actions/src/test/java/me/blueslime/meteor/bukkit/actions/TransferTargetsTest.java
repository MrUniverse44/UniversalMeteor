package me.blueslime.meteor.bukkit.actions;

import me.blueslime.meteor.minecraft.transfer.api.TransferRequest;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TransferTargetsTest {
    @Test
    void nativeAndBackendTargetsAreNotAmbiguous() {
        var direct = TransferTargets.direct("play.example.net", "25565");
        assertEquals("play.example.net", direct.endpoint().host());
        assertEquals(25565, direct.endpoint().port());
        assertInstanceOf(TransferRequest.Backend.class, TransferTargets.backend("network:lobby"));
        assertThrows(
            IllegalArgumentException.class,
            () -> TransferTargets.direct("https://server.example/path", "25565")
        );
        assertThrows(
            IllegalArgumentException.class,
            () -> TransferTargets.direct("server.example", "65536")
        );
        assertThrows(IllegalArgumentException.class, () -> TransferTargets.backend("lobby"));
    }
}
