package me.blueslime.meteor.hytale.core;

import com.hypixel.hytale.server.core.HytaleServer;
import com.hypixel.hytale.server.core.plugin.PluginBase;
import com.hypixel.hytale.server.core.universe.Universe;
import me.blueslime.meteor.core.api.*;
import me.blueslime.meteor.core.logging.MeteorLogger;
import me.blueslime.meteor.platforms.api.*;
import me.blueslime.meteor.platforms.api.scheduler.ExecutionTarget;
import me.blueslime.meteor.platforms.runtime.host.*;
import me.blueslime.meteor.platforms.scheduler.*;
import java.time.Duration;
import java.util.*;
import java.util.function.BooleanSupplier;

/** Opt-in host from Hytale plugin lifecycle. World and player operations are not Bukkit aliases. */
public final class HytaleCore {
    private HytaleCore() {}

    public static final CapabilityKey<HytaleWorldAccess> WORLDS = CapabilityKey
        .of("meteor:hytale/worlds", HytaleWorldAccess.class);
    public static final NamespacedKey WORLDS_ID = NamespacedKey.parse("meteor:hytale-worlds");
    public static final String VERIFIED_SDK_VERSION = "0.8.3";

    public static PlatformHost.Builder builder(
        PluginBase plugin,
        MeteorIdentity identity,
        MeteorLogger logger,
        BooleanSupplier lifecycleCaller,
        SchedulerLimits limits,
        Duration maximumWorldQueueWait,
        Set<HytaleWorldAccess.Endpoint> allowedReferrals
    ) {
        Objects.requireNonNull(plugin);
        var version = HytaleServer.class.getPackage().getImplementationVersion();
        if (!VERIFIED_SDK_VERSION.equals(version)) {
            throw new UnsupportedOperationException(
                "Unsupported Hytale Server version: " + version
            );
        }
        var worlds = new HytaleWorldAccess(Universe::get, allowedReferrals);
        var descriptor = new PlatformDescriptor(
            identity,
            PlatformType.HYTALE_BACKEND,
            "Hytale Server",
            version
        );
        return PlatformHost.builder(
            descriptor,
            plugin.getDataDirectory(),
            logger,
            io -> {
                var worldDispatch = new HytaleDispatch(Universe::get, maximumWorldQueueWait);
                return new ManagedPlatformScheduler(
                    new RoutingSchedulerDispatch(
                        Map.of(
                            ExecutionTarget.Kind.REGION,
                            worldDispatch,
                            ExecutionTarget.Kind.ENTITY,
                            new HytaleEntityDispatch(
                                Universe::get,
                                worldDispatch
                            ),
                            ExecutionTarget.Kind.ASYNC,
                            new CoreAsyncDispatch(
                                io,
                                identity.id().child("async")
                            )
                        )
                    ),
                    limits
                );
            }
        )
            .controlCaller(Objects.requireNonNull(lifecycleCaller))
            .capabilities(PlatformCapabilities.builder().add(WORLDS, worlds).build())
            .feature(
                HostFeature.of(
                    WORLDS_ID,
                    context -> new HostFeature.Session() {
                        @Override
                        public void start() {
                            worlds.activate();
                        }

                        @Override
                        public void quiesce() {
                            worlds.retire();
                        }

                        @Override
                        public void close() {
                            worlds.retire();
                        }
                    }
                )
            );
    }

    /**
     * Full native backend composition. Embedders may use builder() and opt into individual
     * features.
     */
    public static PlatformHost.Builder fullBuilder(
        PluginBase plugin,
        MeteorIdentity identity,
        MeteorLogger logger,
        BooleanSupplier lifecycleCaller,
        SchedulerLimits limits,
        Duration maximumWorldQueueWait,
        Set<HytaleWorldAccess.Endpoint> allowedReferrals
    ) {
        return builder(
            plugin,
            identity,
            logger,
            lifecycleCaller,
            limits,
            maximumWorldQueueWait,
            allowedReferrals
        )
            .feature(HytalePresence.feature(plugin, 10000))
            .feature(HytaleStatus.feature())
            .feature(HytalePlayerOperations.feature())
            .feature(HytaleCommands.feature(plugin, "meteor"));
    }

    /** Hytale has world owner threads. X/z are retained only for region-contract addressing. */
    public static ExecutionTarget.Region worldTarget(UUID world) {
        return new ExecutionTarget.Region(
            NamespacedKey.of("hytale", Objects.requireNonNull(world).toString()),
            0,
            0
        );
    }
}
