package me.blueslime.meteor.sponge.core;

import me.blueslime.meteor.core.api.*;
import me.blueslime.meteor.core.logging.MeteorLogger;
import me.blueslime.meteor.platforms.api.*;
import me.blueslime.meteor.platforms.api.scheduler.ExecutionTarget;
import me.blueslime.meteor.platforms.runtime.host.*;
import me.blueslime.meteor.platforms.scheduler.*;
import org.spongepowered.api.Server;
import org.spongepowered.plugin.PluginContainer;
import java.nio.file.Path;
import java.util.*;

/** Start in StartedEngineEvent<Server>. Close during StoppingEngineEvent<Server>. */
public final class SpongeCore {
    private SpongeCore() {}

    public static final CapabilityKey<SpongeRoster> ROSTER = CapabilityKey
        .of("meteor:sponge/roster", SpongeRoster.class);

    public static PlatformHost.Builder builder(
        Server server,
        PluginContainer plugin,
        Path data,
        MeteorIdentity identity,
        MeteorLogger logger,
        SchedulerLimits limits
    ) {
        Objects.requireNonNull(server);
        Objects.requireNonNull(plugin);
        if (!server.onMainThread()) {
            throw new IllegalStateException("Start Sponge adapter on its native server thread");
        }
        var descriptor = new PlatformDescriptor(
            identity,
            PlatformType.SPONGE,
            "Sponge",
            server.game().platform().minecraftVersion().name()
        );
        var roster = new SpongeRoster(server);
        return PlatformHost.builder(
            descriptor,
            data,
            logger,
            io -> new ManagedPlatformScheduler(
                new RoutingSchedulerDispatch(
                    Map.of(
                        ExecutionTarget.Kind.GLOBAL,
                        new SpongeDispatch(server, plugin),
                        ExecutionTarget.Kind.ASYNC,
                        new CoreAsyncDispatch(
                            io,
                            identity.id()
                                .child("async")
                        )
                    )
                ),
                limits
            )
        )
            .controlCaller(server::onMainThread)
            .capabilities(PlatformCapabilities.builder().add(ROSTER, roster).build())
            .feature(
                HostFeature.of(
                    NamespacedKey.parse("meteor:sponge-roster"),
                    context -> new HostFeature.Session() {
                        @Override
                        public void start() {
                            roster.activate();
                        }

                        @Override
                        public void quiesce() {
                            roster.retire();
                        }

                        @Override
                        public void close() {
                            roster.retire();
                        }
                    }
                )
            );
    }
}
