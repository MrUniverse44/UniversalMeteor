package me.blueslime.meteor.minecraft.skins.codec;

import me.blueslime.meteor.minecraft.skins.api.SkinTexture;
import me.blueslime.meteor.serialization.api.DataValue.*;
import me.blueslime.meteor.serialization.json.JsonFormat;
import java.net.URI;
import java.nio.*;
import java.nio.charset.*;
import java.util.*;

/**
 * Strict Base64/JSON decoder, preserving the original property without claiming signature
 * verification.
 */
public final class SkinPropertyCodec {
    private SkinPropertyCodec() {}

    public static SkinTexture decode(SkinTexture.Property property) {
        try {
            byte[] bytes = Base64.getDecoder().decode(property.value());
            String json = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
            var root = (ObjectValue) new JsonFormat().decode(json);
            var textures = (ObjectValue) root.values().get("textures");
            var skin = (ObjectValue) textures.values().get("SKIN");
            String raw = ((StringValue) skin.values().get("url")).value();
            return new SkinTexture(URI.create(raw), Optional.of(property));
        } catch (RuntimeException | CharacterCodingException e) {
            throw new IllegalArgumentException("Invalid skin texture property", e);
        }
    }
}
