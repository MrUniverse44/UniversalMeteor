package me.blueslime.meteor.velocity.status;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import com.velocitypowered.api.proxy.InboundConnection;
import com.velocitypowered.api.proxy.server.ServerPing;
import com.velocitypowered.api.event.proxy.ProxyPingEvent;
import me.blueslime.meteor.minecraft.status.api.*;
import me.blueslime.meteor.text.api.Text;
import net.kyori.adventure.text.Component;
import java.lang.reflect.Proxy;
import java.util.*;

class VelocityStatusTest {
    @Test
    void mapsRealVelocityPing() {
        var conn = (InboundConnection) Proxy.newProxyInstance(
            InboundConnection.class.getClassLoader(),
            new Class<?>[] { InboundConnection.class },
            (p, m, a) -> {
                throw new AssertionError("No connection I/O: " + m);
            }
        );
        var e = new ProxyPingEvent(
            conn,
            new ServerPing(
                new ServerPing.Version(767, "old"),
                new ServerPing.Players(1, 10, List.of()),
                Component.text("old"),
                null
            )
        );
        var s = new StatusSnapshot(
            Text.plain("new"),
            new StatusSnapshot.Version("Meteor", -1),
            Optional.empty(),
            Optional.empty()
        );
        VelocityStatus.apply(
            e,
            new PreparedStatus<>(
                s,
                new VelocityStatus.Presentation(Component.text("new"), null, null)
            ),
            false
        );
        assertEquals(Component.text("new"), e.getPing().getDescriptionComponent());
        assertEquals(767, e.getPing().getVersion().getProtocol());
        assertEquals("Meteor", e.getPing().getVersion().getName());
        assertTrue(e.getPing().getPlayers().isEmpty());
    }

    @Test
    void explicitPatchPreservesPlayersTextAndVersion() {
        var conn = (InboundConnection) Proxy.newProxyInstance(
            InboundConnection.class.getClassLoader(),
            new Class<?>[] { InboundConnection.class },
            (p, m, a) -> {
                throw new AssertionError(m);
            }
        );
        var nativePlayers = new ServerPing.Players(1, 10, List.of());
        var e = new ProxyPingEvent(
            conn,
            new ServerPing(
                new ServerPing.Version(767, "old"),
                nativePlayers,
                Component.text("old"),
                null
            )
        );
        var s = new StatusSnapshot(
            Text.plain("new"),
            new StatusSnapshot.Version("Meteor", -1),
            Optional.empty(),
            Optional.empty(),
            StatusFields.PRESERVE
        );
        var prepared = new PreparedStatus<>(
            s,
            new VelocityStatus.Presentation(Component.text("new"), null, null)
        );
        VelocityStatus.apply(e, prepared, true);
        assertEquals(Component.text("old"), e.getPing().getDescriptionComponent());
        assertSame(nativePlayers, e.getPing().getPlayers().orElseThrow());
        assertEquals(767, e.getPing().getVersion().getProtocol());
        assertEquals("old", e.getPing().getVersion().getName());
        var remove = new StatusFields(
            false,
            true,
            false,
            StatusFields.OptionalField.REMOVE,
            StatusFields.OptionalField.PRESERVE
        );
        VelocityStatus.apply(
            e,
            new PreparedStatus<>(s.withFields(remove), prepared.nativePresentation()),
            true
        );
        assertTrue(e.getPing().getPlayers().isEmpty());
        assertEquals("Meteor", e.getPing().getVersion().getName());
    }
}
