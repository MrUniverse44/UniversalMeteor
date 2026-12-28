package me.blueslime.meteor.bungeecord.status;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import net.md_5.bungee.api.ServerPing;
import net.md_5.bungee.api.chat.TextComponent;
import me.blueslime.meteor.minecraft.status.api.*;
import me.blueslime.meteor.text.api.Text;
import java.util.*;

class BungeeStatusTest {
    @Test
    void nativeMapping() {
        var ping = new ServerPing(
            new ServerPing.Protocol("old", 767),
            new ServerPing.Players(10, 1, new ServerPing.PlayerInfo[0]),
            new TextComponent("old"),
            null
        );
        var snap = new StatusSnapshot(
            Text.plain("Meteor"),
            new StatusSnapshot.Version("Meteor", -1),
            Optional.of(new StatusSnapshot.Players(3, 50, List.of())),
            Optional.empty()
        );
        BungeeStatus.apply(
            ping,
            new PreparedStatus<>(
                snap,
                new BungeeStatus.Presentation(new TextComponent("Meteor"), null)
            ),
            false
        );
        assertEquals(767, ping.getVersion().getProtocol());
        assertEquals(3, ping.getPlayers().getOnline());
        assertEquals("Meteor", ping.getDescriptionComponent().toPlainText());
    }

    @Test
    void explicitPatchPreservesNativePlayersAndMessage() {
        var players = new ServerPing.Players(10, 1, new ServerPing.PlayerInfo[0]);
        var ping = new ServerPing(
            new ServerPing.Protocol("old", 767),
            players,
            new TextComponent("old"),
            null
        );
        var snap = new StatusSnapshot(
            Text.plain("Meteor"),
            new StatusSnapshot.Version("Meteor", -1),
            Optional.empty(),
            Optional.empty(),
            StatusFields.PRESERVE
        );
        var prepared = new PreparedStatus<>(
            snap,
            new BungeeStatus.Presentation(new TextComponent("Meteor"), null)
        );
        BungeeStatus.apply(ping, prepared, true);
        assertEquals(767, ping.getVersion().getProtocol());
        assertEquals("old", ping.getVersion().getName());
        assertSame(players, ping.getPlayers());
        assertEquals("old", ping.getDescriptionComponent().toPlainText());
        var remove = new StatusFields(
            true,
            false,
            false,
            StatusFields.OptionalField.REMOVE,
            StatusFields.OptionalField.PRESERVE
        );
        BungeeStatus.apply(
            ping,
            new PreparedStatus<>(snap.withFields(remove), prepared.nativePresentation()),
            true
        );
        assertNull(ping.getPlayers());
        assertEquals("Meteor", ping.getDescriptionComponent().toPlainText());
    }
}
