package me.blueslime.meteor.bukkit.skins;

import me.blueslime.meteor.minecraft.skins.api.SkinTexture;
import org.bukkit.Bukkit;
import org.bukkit.inventory.meta.SkullMeta;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Pure profile construction on the item's owning native lane. No blocking profile lookup. */
public final class BukkitSkins {
    private BukkitSkins() {}

    public static void apply(SkullMeta meta, SkinTexture texture) {
        try {
            UUID id = UUID.nameUUIDFromBytes(
                texture.url().toString().getBytes(StandardCharsets.UTF_8)
            );
            var profile = Bukkit.createPlayerProfile(id);
            var textures = profile.getTextures();
            textures.setSkin(texture.url().toURL());
            profile.setTextures(textures);
            meta.setOwnerProfile(profile);
        } catch (java.net.MalformedURLException e) {
            throw new IllegalArgumentException("Invalid texture URL", e);
        }
    }
}
