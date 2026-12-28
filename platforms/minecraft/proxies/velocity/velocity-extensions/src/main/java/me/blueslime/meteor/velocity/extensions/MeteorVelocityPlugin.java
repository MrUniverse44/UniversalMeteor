package me.blueslime.meteor.velocity.extensions;

import me.blueslime.meteor.velocity.commands.VelocityCommands;
import com.google.inject.Inject;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.event.proxy.ProxyShutdownEvent;
import com.velocitypowered.api.plugin.Plugin;
import com.velocitypowered.api.plugin.annotation.DataDirectory;
import com.velocitypowered.api.proxy.ProxyServer;
import me.blueslime.meteor.core.api.MeteorIdentity;
import me.blueslime.meteor.platforms.runtime.host.PlatformHost;
import me.blueslime.meteor.platforms.scheduler.SchedulerLimits;
import me.blueslime.meteor.velocity.core.VelocityCore;
import me.blueslime.meteor.velocity.core.VelocityEvents;
import me.blueslime.meteor.velocity.players.VelocityPlayers;
import me.blueslime.meteor.velocity.network.VelocityNetwork;
import me.blueslime.meteor.velocity.status.VelocityStatus;
import me.blueslime.meteor.velocity.transfer.VelocityTransfers;
import me.blueslime.meteor.platforms.runtime.host.HostFeature;
import org.slf4j.Logger;
import java.nio.file.Path;

@Plugin(
    id = "universalmeteor",
    name = "UniversalMeteor",
    version = "4.0.0-SNAPSHOT",
    description = "UniversalMeteor v4 Velocity host"
)
public final class MeteorVelocityPlugin {
    private final ProxyServer proxy;
    private final Logger logger;
    private final Path directory;
    private volatile PlatformHost host;

    @Inject
    public MeteorVelocityPlugin(ProxyServer proxy, Logger logger, @DataDirectory Path directory) {
        this.proxy = proxy;
        this.logger = logger;
        this.directory = directory;
    }

    @Subscribe
    public void initialize(ProxyInitializeEvent event) {
        var extensions = VelocityExtensions.feature(
            getClass().getClassLoader(),
            java.util.Map.of(),
            java.util.Set.of(
                "me.blueslime.meteor.minecraft",
                "me.blueslime.meteor.text.api",
                "me.blueslime.meteor.commands.api",
                "me.blueslime.meteor.commands.runtime"
            ),
            java.util.List.of(),
            java.util.List.of()
        );
        var status = new VelocityStatus(proxy, this, false);
        host = VelocityCore.builder(
            proxy,
            this,
            directory,
            MeteorIdentity.of("meteor:velocity", "4.0.0"),
            logger,
            SchedulerLimits.of(256, 64)
        )
            .feature(VelocityPlayers.feature(proxy, this, 10000))
            .feature(VelocityNetwork.feature(proxy, this, 2048))
            .feature(
                VelocityNetwork.probes(
                    com.velocitypowered.api.network.ProtocolVersion.MAXIMUM_VERSION
                        .getProtocol(),
                    128,
                    java.time.Duration.ofSeconds(3)
                )
            )
            .feature(VelocityTransfers.feature(proxy, 256))
            .feature(status.feature())
            .feature(
                VelocityCommands.gatewayFeature(
                    proxy,
                    this,
                    "meteor",
                    VelocityPlayers.ID
                )
            )
            .feature(
                new HostFeature(
                    extensions.id(),
                    java.util.Set.of(
                        VelocityEvents.ID,
                        VelocityPlayers.ID,
                        VelocityNetwork.ID,
                        VelocityNetwork.PROBES,
                        VelocityStatus.ID,
                        VelocityTransfers.ID,
                        VelocityCommands.ID
                    ),
                    extensions.factory()
                )
            )
            .build();
        host.start();
        logger.info("UniversalMeteor Velocity host running");
    }

    public PlatformHost host() {
        var value = host;
        if (value == null) {
            throw new IllegalStateException("Velocity host not initialized");
        }
        return value;
    }

    @Subscribe
    public void shutdown(ProxyShutdownEvent event) {
        var value = host;
        if (value != null) {
            try {
                value.close();
            } catch (RuntimeException blocked) {
                logger.error(
                    "Meteor shutdown blocked; do not force-close active classloaders",
                    blocked
                );
            }
        }
    }
}
