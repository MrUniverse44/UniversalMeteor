package me.blueslime.meteor.bukkit.packetevents.entities;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ViewerBindingTest {
    @Test
    void reconnectCannotReuseOldChannelOrSession() {
        var session = UUID.randomUUID();
        Object channel = new String("same");
        var bound = new ViewerBinding(session, channel);
        assertTrue(bound.matches(session, channel));
        assertFalse(bound.matches(session, new String("same")));
        assertFalse(bound.matches(UUID.randomUUID(), channel));
    }
}
