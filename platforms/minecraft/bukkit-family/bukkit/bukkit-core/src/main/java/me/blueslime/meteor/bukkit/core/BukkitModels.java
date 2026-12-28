package me.blueslime.meteor.bukkit.core;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.minecraft.model.*;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import java.util.Objects;

/** Snapshot conversion on a classic owning thread. Never exports the original native object. */
public final class BukkitModels {
    private final Plugin plugin;

    public BukkitModels(Plugin plugin) {
        this.plugin = Objects.requireNonNull(plugin);
        me.blueslime.meteor.bukkit.scheduler.BukkitSchedulers.requireClassic(plugin);
    }

    private void check() {
        if (!plugin.getServer().isPrimaryThread()) {
            throw new IllegalStateException("Native Bukkit snapshot requires primary thread");
        }
    }

    public PlayerId player(Player player) {
        check();
        return new PlayerId(Objects.requireNonNull(player).getUniqueId());
    }

    public WorldId world(World world) {
        check();
        return new WorldId(NamespacedKey.parse(Objects.requireNonNull(world).getKey().toString()));
    }

    public MinecraftLocation location(Location location) {
        check();
        Objects.requireNonNull(location);
        return new MinecraftLocation(
            world(Objects.requireNonNull(location.getWorld(), "Location has no world")),
            location.getX(),
            location.getY(),
            location.getZ(),
            location.getYaw(),
            location.getPitch()
        );
    }
}
