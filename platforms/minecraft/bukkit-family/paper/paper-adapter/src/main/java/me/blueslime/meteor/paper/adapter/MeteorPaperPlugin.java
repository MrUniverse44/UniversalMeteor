package me.blueslime.meteor.paper.adapter;

import me.blueslime.meteor.paper.commands.PaperCommands;
import me.blueslime.meteor.bukkit.extensions.BukkitExtensions;
import me.blueslime.meteor.bukkit.core.BukkitEvents;
import me.blueslime.meteor.bukkit.players.BukkitPlayers;
import me.blueslime.meteor.bukkit.transfer.BukkitTransfers;
import me.blueslime.meteor.paper.status.PaperStatus;
import me.blueslime.meteor.minecraft.model.ServerId;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.platforms.runtime.host.HostFeature;
import me.blueslime.meteor.core.api.MeteorIdentity;
import me.blueslime.meteor.paper.core.PaperCore;
import me.blueslime.meteor.paper.scheduler.PaperSchedulers;
import me.blueslime.meteor.platforms.runtime.host.PlatformHost;
import me.blueslime.meteor.platforms.scheduler.SchedulerLimits;
import org.bukkit.plugin.java.JavaPlugin;

/** Thin native bootstrap. User-owned extension artifacts are never automatically loaded. */
public final class MeteorPaperPlugin extends JavaPlugin {
    private PlatformHost host;

    @Override
    public void onEnable() {
        var identity = MeteorIdentity.of("meteor:paper", "4.0.0");
        var limits = SchedulerLimits.of(256, 64);
        var extensions = BukkitExtensions.feature(
            getClass().getClassLoader(),
            java.util.Map.of(),
            java.util.Set.of(
                "io.papermc.paper",
                "com.destroystokyo.paper",
                "net.kyori.adventure",
                "me.blueslime.meteor.minecraft",
                "me.blueslime.meteor.text.api",
                "me.blueslime.meteor.commands.api",
                "me.blueslime.meteor.commands.runtime"
            )
        );
        var status = new PaperStatus(this, false);
        host = PaperCore.builder(this, identity, limits)
            .scheduler(io -> PaperSchedulers.create(this, identity.id(), io, limits))
            .feature(
                BukkitPlayers.feature(
                    this,
                    new ServerId(NamespacedKey.parse("meteor:local-paper")),
                    10000
                )
            )
            .feature(BukkitTransfers.feature(this, 256))
            .feature(status.feature())
            .feature(PaperCommands.feature(this, "meteor", BukkitPlayers.ID))
            .feature(
                new HostFeature(
                    extensions.id(),
                    java.util.Set.of(
                        BukkitEvents.ID,
                        BukkitPlayers.ID,
                        BukkitTransfers.ID,
                        PaperStatus.ID,
                        PaperCommands.ID
                    ),
                    extensions.factory()
                )
            )
            .build();
        host.start();
        getLogger().info("UniversalMeteor Paper host running");
    }

    public PlatformHost host() {
        if (host == null) {
            throw new IllegalStateException("Paper plugin not initialized");
        }
        return host;
    }

    @Override
    public void onDisable() {
        if (host != null) {
            try {
                host.close();
            } catch (RuntimeException blocked) {
                getLogger()
                    .log(
                        java.util.logging.Level.SEVERE,
                        "Meteor did not retire safely; native shutdown/restart required. Do not force-close classloaders.",
                        blocked
                    );
            }
        }
    }
}
