package me.blueslime.meteor.proxy.common;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ProxyServerIdsTest {
    @Test
    void distinctNativeNames() {
        assertNotEquals(ProxyServerIds.fromNative("Lobby"), ProxyServerIds.fromNative("lobby"));
        assertEquals(ProxyServerIds.fromNative("Lobby #1"), ProxyServerIds.fromNative("Lobby #1"));
    }
}
