package me.blueslime.meteor.folia.adapter;

import me.blueslime.meteor.paper.commands.PaperCommands;
import me.blueslime.meteor.folia.core.FoliaCore;
import me.blueslime.meteor.folia.scheduler.*;
import me.blueslime.meteor.bukkit.core.BukkitEvents;
import me.blueslime.meteor.bukkit.extensions.BukkitExtensions;
import me.blueslime.meteor.paper.status.PaperStatus;
import me.blueslime.meteor.minecraft.model.ServerId;
import me.blueslime.meteor.core.api.*;
import me.blueslime.meteor.platforms.runtime.host.*;
import me.blueslime.meteor.platforms.scheduler.SchedulerLimits;
import org.bukkit.plugin.java.JavaPlugin;
import java.util.*;

public final class MeteorFoliaPlugin extends JavaPlugin {
    private PlatformHost host;

    @Override
    public void onEnable() {
        var identity = MeteorIdentity.of("meteor:folia", "4.0.0");
        var port = new FoliaNativePort(this);
        var extensions = BukkitExtensions.feature(
            getClassLoader(),
            Map.of(),
            Set.of(
                "io.papermc.paper",
                "com.destroystokyo.paper",
                "net.kyori.adventure",
                "me.blueslime.meteor.minecraft",
                "me.blueslime.meteor.text.api",
                "me.blueslime.meteor.commands.api",
                "me.blueslime.meteor.commands.runtime"
            )
        );
        var status = new PaperStatus(this, false, () -> getServer().isGlobalTickThread());
        host = FoliaCore.builder(
            this,
            identity,
            io -> FoliaSchedulers.create(
                port,
                identity.id(),
                io,
                SchedulerLimits.of(256, 64)
            )
        )
            .feature(
                FoliaPresence.feature(
                    this,
                    port,
                    new ServerId(NamespacedKey.parse("meteor:local-folia")),
                    10000
                )
            )
            .feature(FoliaTransfers.feature(port, 256))
            .feature(status.feature())
            .feature(PaperCommands.feature(this, "meteor", FoliaPresence.ID))
            .feature(
                new HostFeature(
                    extensions.id(),
                    Set.of(
                        BukkitEvents.ID,
                        FoliaPresence.ID,
                        FoliaTransfers.ID,
                        PaperStatus.ID,
                        PaperCommands.ID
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
                getLogger().log(java.util.logging.Level.SEVERE, "Folia retirement blocked", ex);
            }
        }
    }
}
