package me.blueslime.meteor.paper.status;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import com.destroystokyo.paper.event.server.PaperServerListPingEvent;
import com.destroystokyo.paper.event.server.PaperServerListPingEvent.ListedPlayerInfo;
import com.destroystokyo.paper.network.StatusClient;
import me.blueslime.meteor.minecraft.status.api.*;
import me.blueslime.meteor.minecraft.model.PlayerId;
import me.blueslime.meteor.text.api.Text;
import net.kyori.adventure.text.Component;
import java.net.*;
import java.util.*;

class PaperStatusTest {
    @Test
    void mapsRealPaperEvent() {
        var client = new StatusClient() {
            public InetSocketAddress getAddress() {
                return new InetSocketAddress(InetAddress.getLoopbackAddress(), 40000);
            }

            public int getProtocolVersion() {
                return 767;
            }

            public InetSocketAddress getVirtualHost() {
                return InetSocketAddress.createUnresolved("test", 25565);
            }
        };
        var e = new PaperServerListPingEvent(
            client,
            Component.text("old"),
            1,
            10,
            "old",
            767,
            null
        );
        var id = UUID.randomUUID();
        var s = new StatusSnapshot(
            Text.plain("new"),
            new StatusSnapshot.Version("Meteor", -1),
            Optional.of(
                new StatusSnapshot.Players(
                    9,
                    100,
                    List.of(
                        new StatusSnapshot.Sample(
                            new PlayerId(id),
                            "sample"
                        )
                    )
                )
            ),
            Optional.empty()
        );
        var n = new PaperStatus.Presentation(
            Component.text("new"),
            List.of(new ListedPlayerInfo("sample", id)),
            Optional.empty()
        );
        PaperStatus.apply(e, new PreparedStatus<>(s, n), false);
        assertEquals(Component.text("new"), e.motd());
        assertEquals(9, e.getNumPlayers());
        assertEquals(100, e.getMaxPlayers());
        assertEquals(767, e.getProtocolVersion());
        assertEquals("Meteor", e.getVersion());
        assertEquals(id, e.getListedPlayers().getFirst().id());
        PaperStatus.apply(e, new PreparedStatus<>(s, n), true);
        assertEquals(-1, e.getProtocolVersion());
    }

    @Test
    void explicitPatchPreservesAndHidesPlayers() {
        var client = new StatusClient() {
            public InetSocketAddress getAddress() {
                return new InetSocketAddress(InetAddress.getLoopbackAddress(), 40000);
            }

            public int getProtocolVersion() {
                return 767;
            }

            public InetSocketAddress getVirtualHost() {
                return InetSocketAddress.createUnresolved("test", 25565);
            }
        };
        var e = new PaperServerListPingEvent(
            client,
            Component.text("old"),
            1,
            10,
            "old",
            767,
            null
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
            new PaperStatus.Presentation(
                Component.text("new"),
                List.of(),
                Optional.empty()
            )
        );
        PaperStatus.apply(e, prepared, true);
        assertEquals(Component.text("old"), e.motd());
        assertEquals("old", e.getVersion());
        assertEquals(767, e.getProtocolVersion());
        assertEquals(1, e.getNumPlayers());
        var remove = new StatusFields(
            false,
            false,
            false,
            StatusFields.OptionalField.REMOVE,
            StatusFields.OptionalField.PRESERVE
        );
        PaperStatus.apply(
            e,
            new PreparedStatus<>(s.withFields(remove), prepared.nativePresentation()),
            true
        );
        assertTrue(e.shouldHidePlayers());
    }
}
