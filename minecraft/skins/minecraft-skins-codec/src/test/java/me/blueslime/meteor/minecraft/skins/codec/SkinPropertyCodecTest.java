package me.blueslime.meteor.minecraft.skins.codec;

import me.blueslime.meteor.minecraft.skins.api.SkinTexture;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SkinPropertyCodecTest {
    private final String hash = "a".repeat(64);

    @Test
    void validatesTextureAndSignedProperty() {
        var url = "http://textures.minecraft.net/texture/" + hash;
        String json = "{\"textures\":{\"SKIN\":{\"url\":\"" + url + "\"}}}";
        var prop = new SkinTexture.Property(
            Base64.getEncoder().encodeToString(json.getBytes(StandardCharsets.UTF_8)),
            Optional.of("signature")
        );
        var texture = SkinPropertyCodec.decode(prop);
        assertEquals("https://textures.minecraft.net/texture/" + hash, texture.url().toString());
        assertEquals(prop, texture.property().orElseThrow());
        assertThrows(
            IllegalArgumentException.class,
            () -> new SkinTexture(
                URI.create("https://evil.example/texture/" + hash),
                Optional.empty()
            )
        );
        assertThrows(
            IllegalArgumentException.class,
            () -> SkinPropertyCodec.decode(
                new SkinTexture.Property("not base64", Optional.empty())
            )
        );
    }
}
