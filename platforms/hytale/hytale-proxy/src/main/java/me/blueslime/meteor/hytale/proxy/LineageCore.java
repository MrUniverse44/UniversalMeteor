package me.blueslime.meteor.hytale.proxy;

import me.blueslime.meteor.core.api.*;
import me.blueslime.meteor.core.logging.MeteorLogger;
import me.blueslime.meteor.platforms.api.*;
import me.blueslime.meteor.platforms.runtime.host.*;
import me.blueslime.meteor.platforms.scheduler.*;
import ru.hytalemodding.lineage.api.mod.*;
import java.util.*;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import ru.hytalemodding.lineage.api.command.CommandSender;
import ru.hytalemodding.lineage.api.player.ProxyPlayer;

/**
 * Optional Lineage 0.4.0 API integration, not a QUIC implementation. Host controls lifecycle. Only
 * async wall-time scheduling is exposed.
 */
public final class LineageCore {
    private LineageCore() {}

    public static final CapabilityKey<LineageRoster> ROSTER = CapabilityKey
        .of("meteor:hytale/lineage-roster", LineageRoster.class);

    public static PlatformHost.Builder builder(
        ModContext mod,
        String proxyRuntimeVersion,
        MeteorIdentity identity,
        BooleanSupplier lifecycleCaller,
        BooleanSupplier rosterCaller,
        SchedulerLimits limits
    ) {
        return builder(
            mod,
            proxyRuntimeVersion,
            identity,
            lifecycleCaller,
            rosterCaller,
            limits,
            Set.of(),
            sender -> sender instanceof ProxyPlayer player
                ? Optional.of(player)
                : Optional.empty()
        );
    }

    public static PlatformHost.Builder builder(
        ModContext mod,
        String proxyRuntimeVersion,
        MeteorIdentity identity,
        BooleanSupplier lifecycleCaller,
        BooleanSupplier nativeCaller,
        SchedulerLimits limits,
        Set<String> allowedBackends,
        Function<CommandSender, Optional<ProxyPlayer>> exactPlayerResolver
    ) {
        Objects.requireNonNull(mod);
        Objects.requireNonNull(exactPlayerResolver);
        Objects.requireNonNull(nativeCaller);
        if (!mod.getModInfo().getApiVersion().equals("0.4.0")) {
            throw new UnsupportedOperationException("Adapter requires Lineage API 0.4.0");
        }
        if (!mod.getCapabilities()
            .containsAll(Set.of(ModCapability.PLAYERS, ModCapability.BACKENDS))) {
            throw new SecurityException("Lineage must explicitly grant PLAYERS and BACKENDS");
        }
        var descriptor = new PlatformDescriptor(
            identity,
            PlatformType.HYTALE_PROXY,
            "Lineage (API 0.4.0)",
            proxyRuntimeVersion
        );
        var roster = new LineageRoster(mod.getPlayers(), mod.getBackends(), nativeCaller);
        var builder = PlatformHost.builder(
            descriptor,
            mod.getDataDirectory(),
            MeteorLogger.slf4j(identity.id(), mod.getLogger()),
            io -> new ManagedPlatformScheduler(
                new CoreAsyncDispatch(
                    io,
                    identity.id().child("async")
                ),
                limits
            )
        )
            .controlCaller(Objects.requireNonNull(lifecycleCaller))
            .capabilities(PlatformCapabilities.builder().add(ROSTER, roster).build())
            .feature(
                HostFeature.of(
                    NamespacedKey.parse("meteor:lineage-roster"),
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
            )
            .feature(LineagePresence.feature(mod));
        if (mod.getCapabilities()
            .containsAll(Set.of(ModCapability.COMMANDS, ModCapability.PERMISSIONS))) {
            builder.feature(LineageCommands.feature(mod, nativeCaller, exactPlayerResolver));
        }
        if (mod.getCapabilities().contains(ModCapability.ROUTING)
            || mod.getCapabilities().contains(ModCapability.MESSAGING)) {
            builder.feature(LineageNetwork.feature(mod, nativeCaller, allowedBackends));
        }
        return builder;
    }
}
