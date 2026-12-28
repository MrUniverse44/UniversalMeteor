package me.blueslime.meteor.bukkit.skinsrestorer;

import me.blueslime.meteor.minecraft.skins.api.*;
import net.skinsrestorer.api.SkinsRestorer;
import net.skinsrestorer.api.property.*;
import net.skinsrestorer.api.storage.PlayerStorage;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SkinsRestorerAdapterTest {
    @Test
    void exactSdkDetachedPropertyAndIdentifierRetirement() throws Exception {
        UUID player = UUID.randomUUID();
        String url = "https://textures.minecraft.net/texture/" + "a".repeat(64);
        String value = Base64.getEncoder()
            .encodeToString(
                ("{\"textures\":{\"SKIN\":{\"url\":\"" + url + "\"}}}")
                    .getBytes(StandardCharsets.UTF_8)
            );
        var storage = (PlayerStorage) Proxy.newProxyInstance(
            getClass().getClassLoader(),
            new Class<?>[] { PlayerStorage.class },
            (p, m, a) -> switch (m.getName()) {
            case "getSkinOfPlayer" ->
                Optional.of(
                    SkinProperty.of(value, "signature")
                );
            case "getSkinIdOfPlayer" ->
                Optional.of(SkinIdentifier.ofPlayer(player));
            default -> throw new AssertionError(m);
            }
        );
        var api = (SkinsRestorer) Proxy.newProxyInstance(
            getClass().getClassLoader(),
            new Class<?>[] { SkinsRestorer.class },
            (p, m, a) -> {
                if (m.getName().equals("getPlayerStorage")) {
                    return storage;
                }
                throw new AssertionError(m);
            }
        );
        var adapter = new SkinsRestorerProviderAdapter(api);
        assertEquals(
            url,
            adapter.find(new SkinRequest.PlayerId(player)).orElseThrow().url().toString()
        );
        var id = adapter.identifier(player).orElseThrow();
        assertEquals("PLAYER", id.type());
        assertEquals(player.toString(), id.id());
        adapter.retire();
        assertFalse(adapter.available());
        assertTrue(adapter.awaitIdle(Duration.ofMillis(1)));
        assertThrows(
            IllegalStateException.class,
            () -> adapter.find(new SkinRequest.PlayerId(player))
        );
    }
}
