package me.blueslime.meteor.spigot.adapter;

import me.blueslime.meteor.bukkit.commands.BukkitCommands;
import me.blueslime.meteor.spigot.core.SpigotCore;
import me.blueslime.meteor.bukkit.core.BukkitEvents;
import me.blueslime.meteor.bukkit.extensions.BukkitExtensions;
import me.blueslime.meteor.bukkit.players.BukkitPlayers;
import me.blueslime.meteor.bukkit.status.BukkitStatus;
import me.blueslime.meteor.bukkit.transfer.BukkitTransfers;
import me.blueslime.meteor.minecraft.model.ServerId;
import me.blueslime.meteor.core.api.*;
import me.blueslime.meteor.platforms.runtime.host.*;
import me.blueslime.meteor.platforms.scheduler.SchedulerLimits;
import org.bukkit.plugin.java.JavaPlugin;
import java.util.*;

/** Classic Spigot plugin host. Status untouched until explicit publication. */
public final class MeteorSpigotPlugin extends JavaPlugin {
    private PlatformHost host;

    public void onEnable() {
        var identity = MeteorIdentity.of("meteor:spigot", "4.0.0");
        var status = new BukkitStatus(this, true);
        var extensions = BukkitExtensions.feature(
            getClassLoader(),
            Map.of(),
            Set.of(
                "me.blueslime.meteor.minecraft",
                "me.blueslime.meteor.text.api",
                "me.blueslime.meteor.commands.api",
                "me.blueslime.meteor.commands.runtime"
            )
        );
        host = SpigotCore.builder(this, identity, SchedulerLimits.of(256, 64))
            .feature(
                BukkitPlayers.feature(
                    this,
                    new ServerId(NamespacedKey.parse("meteor:local-spigot")),
                    10000
                )
            )
            .feature(BukkitTransfers.feature(this, 256))
            .feature(status.feature())
            .feature(
                BukkitCommands.gatewayFeature(
                    this,
                    "meteor",
                    true,
                    BukkitPlayers.ID
                )
            )
            .feature(
                new HostFeature(
                    extensions.id(),
                    Set.of(
                        BukkitEvents.ID,
                        BukkitPlayers.ID,
                        BukkitTransfers.ID,
                        BukkitStatus.ID,
                        BukkitCommands.ID
                    ),
                    extensions.factory()
                )
            )
            .build();
        host.start();
    }

    public PlatformHost host() {
        if (host == null) {
            throw new IllegalStateException("Host not started");
        }
        return host;
    }

    public void onDisable() {
        if (host != null) {
            try {
                host.close();
            } catch (RuntimeException ex) {
                getLogger().log(java.util.logging.Level.SEVERE, "Meteor retirement blocked", ex);
            }
        }
    }
}
