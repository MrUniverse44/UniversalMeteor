package me.blueslime.meteor.bukkit.packetevents.entities;

import me.blueslime.meteor.minecraft.skins.api.SkinTexture;
import me.blueslime.meteor.minecraft.skins.codec.SkinPropertyCodec;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PacketSkinProfileTest {
    @Test
    void generatesStableIdAndCanonicalTextureProperty() {
        var texture = SkinTexture.ofHash("a".repeat(64));
        var profile = PacketVirtualEntities.profile(texture);
        assertEquals(profile.getId(), PacketVirtualEntities.profile(texture).getId());
        var property = profile.getProperties().getFirst();
        assertEquals("textures", property.getName());
        assertEquals(
            texture.url(),
            SkinPropertyCodec.decode(
                new SkinTexture.Property(property.getValue(), Optional.empty())
            )
                .url()
        );
        assertNull(property.getSignature());
        var signed = new SkinTexture(
            texture.url(),
            Optional.of(
                new SkinTexture.Property(
                    property.getValue(),
                    Optional.of("signature")
                )
            )
        );
        assertEquals(
            "signature",
            PacketVirtualEntities.profile(signed).getProperties().getFirst().getSignature()
        );
        var mismatch = new SkinTexture(SkinTexture.ofHash("b".repeat(64)).url(), signed.property());
        assertThrows(IllegalArgumentException.class, () -> PacketVirtualEntities.profile(mismatch));
    }
}
