package me.blueslime.meteor.bukkit.packetevents.scoreboards;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SidebarOwnershipTest {
    @Test
    void restoreOnlyKnownPreviousObjectiveWhileStillOwner() {
        var s = new SidebarOwnership();
        s.foreignDisplay("old");
        assertTrue(s.claim("ours"));
        assertFalse(s.claim("ours"));
        assertEquals("old", s.release("ours").orElseThrow());
        s.claim("ours");
        s.foreignDisplay("other");
        assertTrue(s.release("ours").isEmpty());
        assertTrue(s.claim("new"));
        assertEquals("other", s.release("new").orElseThrow());
    }

    @Test
    void missingRemovedOrNewConnectionObjectiveIsNotInvented() {
        var s = new SidebarOwnership();
        s.foreignDisplay("old");
        s.claim("ours");
        s.foreignRemove("old");
        assertTrue(s.release("ours").isEmpty());
        var newConnection = new SidebarOwnership();
        newConnection.claim("ours");
        assertTrue(newConnection.release("ours").isEmpty());
    }
}
