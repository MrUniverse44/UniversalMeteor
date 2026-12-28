package me.blueslime.meteor.bungeecord.extensions;

import me.blueslime.meteor.bungeecord.commands.BungeeCommands;
import me.blueslime.meteor.bungeecord.core.BungeeCore;
import me.blueslime.meteor.bungeecord.scheduler.BungeeSchedulers;
import me.blueslime.meteor.bungeecord.players.BungeePlayers;
import me.blueslime.meteor.bungeecord.network.BungeeNetwork;
import me.blueslime.meteor.bungeecord.status.BungeeStatus;
import me.blueslime.meteor.bungeecord.transfer.BungeeTransfers;
import me.blueslime.meteor.core.api.MeteorIdentity;
import me.blueslime.meteor.platforms.runtime.host.PlatformHost;
import me.blueslime.meteor.platforms.scheduler.SchedulerLimits;
import net.md_5.bungee.api.plugin.Plugin;
import java.time.Duration;
import java.util.*;

public final class MeteorBungeePlugin extends Plugin {
    private PlatformHost host;

    public void onEnable() {
        var identity = MeteorIdentity.of("meteor:bungeecord", "4.0.0");
        var status = new BungeeStatus(this, false);
        host = BungeeCore.builder(
            this,
            identity,
            io -> BungeeSchedulers.virtual(
                identity.id(),
                io,
                SchedulerLimits.of(256, 64)
            )
        )
            .feature(BungeePlayers.feature(this, 10000))
            .feature(BungeeNetwork.feature(this, 2048, Duration.ofSeconds(5)))
            .feature(status.feature())
            .feature(BungeeTransfers.feature(this, 256))
            .feature(BungeeCommands.gatewayFeature(this, "meteor", BungeePlayers.ID))
            .feature(
                BungeeExtensions.feature(
                    getClass().getClassLoader(),
                    Map.of(),
                    Set.of(
                        "me.blueslime.meteor.minecraft",
                        "me.blueslime.meteor.text.api",
                        "me.blueslime.meteor.commands.api",
                        "me.blueslime.meteor.commands.runtime"
                    ),
                    BungeePlayers.ID,
                    BungeeNetwork.ID,
                    BungeeStatus.ID,
                    BungeeTransfers.ID,
                    BungeeCommands.ID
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
            } catch (RuntimeException e) {
                getLogger().log(java.util.logging.Level.SEVERE, "Meteor retirement blocked", e);
            }
        }
    }
}
