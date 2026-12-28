package me.blueslime.meteor.bukkit.viaversion;

import com.viaversion.viaversion.api.protocol.version.ProtocolVersion;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class ViaProtocolsTest {
    static final class Port implements ViaProtocols.Port {
        int major = 5;
        boolean injected;
        Object connection = new Object();
        ProtocolVersion version = ProtocolVersion.v1_21_11;
        boolean reconnect;

        public int majorVersion() {
            return major;
        }

        public boolean injected(UUID id) {
            return injected;
        }

        public Object connection(UUID id) {
            return connection;
        }

        public ProtocolVersion protocol(UUID id) {
            if (reconnect) {
                connection = new Object();
            }
            return version;
        }

        public SortedSet<ProtocolVersion> supported() {
            return new TreeSet<>(Set.of(ProtocolVersion.v1_21_11));
        }
    }

    @Test
    void noFallbackForUninjectedUnknownOrReplacedSession() {
        var port = new Port();
        var adapter = new ViaProtocols(port);
        var id = UUID.randomUUID();
        assertTrue(adapter.clientId(id).isEmpty());
        port.injected = true;
        assertEquals(
            ProtocolVersion.v1_21_11.getOriginalVersion(),
            adapter.clientId(id).orElseThrow().wireId()
        );
        me.blueslime.meteor.minecraft.model.ClientProtocols neutral = adapter;
        assertEquals(
            ProtocolVersion.v1_21_11.getOriginalVersion(),
            neutral.version(new me.blueslime.meteor.minecraft.model.PlayerId(id))
                .orElseThrow()
                .wireId()
        );
        assertEquals(1, neutral.advertised().orElseThrow().size());
        port.version = ProtocolVersion.unknown;
        assertTrue(adapter.clientId(id).isEmpty());
        port.version = ProtocolVersion.v1_21_11;
        port.reconnect = true;
        assertTrue(adapter.clientId(id).isEmpty());
        assertEquals(1, adapter.supported().orElseThrow().size());
        adapter.retire();
        assertFalse(adapter.available());
        assertTrue(adapter.supported().isEmpty());
    }

    @Test
    void unknownMajorRejected() {
        var port = new Port();
        port.major = 6;
        assertThrows(UnsupportedOperationException.class, () -> new ViaProtocols(port));
    }
}
