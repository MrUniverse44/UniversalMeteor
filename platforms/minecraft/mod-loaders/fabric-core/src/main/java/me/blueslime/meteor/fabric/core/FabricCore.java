package me.blueslime.meteor.fabric.core;

import me.blueslime.meteor.core.api.MeteorIdentity;
import me.blueslime.meteor.core.logging.MeteorLogger;
import me.blueslime.meteor.platforms.api.*;
import me.blueslime.meteor.platforms.runtime.host.PlatformHost;
import me.blueslime.meteor.platforms.scheduler.*;
import java.nio.file.Path;
import java.util.*;
import java.util.function.BooleanSupplier;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.metadata.ModMetadata;

/**
 * Explicit loader capability and Meteor lifecycle. Does not expose obfuscated Minecraft classes.
 */
public final class FabricCore {
    private FabricCore() {}

    public static final CapabilityKey<LoadedMods> LOADED_MODS = CapabilityKey
        .of("meteor:fabric/loaded-mods", LoadedMods.class);

    public record Mod(
        String id,
        String name,
        String version
    ) {
        public Mod {
            requireText(id, "id");
            requireText(name, "name");
            requireText(version, "version");
        }
    }

    /** Immutable snapshot of the loader mod list. No native container retained. */
    public record LoadedMods(
        Map<String, Mod> entries
    ) {
        public LoadedMods {
            Objects.requireNonNull(entries);
            var ordered = new TreeMap<String, Mod>();
            entries.forEach(
                (id, mod) -> {
                    if (!id.equals(mod.id())) {
                        throw new IllegalArgumentException("Mod id mismatch");
                    }
                    ordered.put(id, mod);
                }
            );
            entries = Collections.unmodifiableMap(ordered);
        }

        public Optional<Mod> find(String id) {
            return Optional.ofNullable(entries.get(id));
        }

        String versionOf(String id) {
            return find(id).orElseThrow(
                () -> new IllegalStateException("Loader metadata unavailable: " + id)
            )
                .version();
        }
    }

    /** Capture after mod loading completes. This is not a live server-player roster. */
    public static LoadedMods capture(FabricLoader loader) {
        Objects.requireNonNull(loader, "loader");
        return captureMetadata(loader.getAllMods().stream().map(mod -> mod.getMetadata()).toList());
    }

    public static LoadedMods captureMetadata(Iterable<? extends ModMetadata> entries) {
        var mods = new TreeMap<String, Mod>();
        for (var entry : Objects.requireNonNull(entries)) {
            var mod = new Mod(entry.getId(), entry.getName(), entry.getVersion().getFriendlyString());
            if (mods.putIfAbsent(mod.id(), mod) != null) {
                throw new IllegalStateException("Duplicate loader id: " + mod.id());
            }
        }
        return new LoadedMods(mods);
    }

    /**
     * Construct during the native mod lifecycle. Start/close on a caller-selected control lane.
     * Only async wall-time scheduling is advertised. Native tick, region and entity execution
     * explicitly remain unsupported.
     */
    public static PlatformHost.Builder builder(
        FabricLoader loader,
        Path data,
        MeteorIdentity identity,
        MeteorLogger logger,
        BooleanSupplier lifecycleCaller,
        SchedulerLimits limits
    ) {
        var snapshot = capture(loader);
        var descriptor = new PlatformDescriptor(
            identity,
            PlatformType.FABRIC,
            "Fabric " + snapshot.versionOf("fabricloader"),
            snapshot.versionOf("minecraft")
        );
        return PlatformHost.builder(
            descriptor,
            data,
            logger,
            io -> new ManagedPlatformScheduler(
                new CoreAsyncDispatch(io, identity.id().child("async")),
                limits
            )
        )
            .controlCaller(Objects.requireNonNull(lifecycleCaller))
            .capabilities(PlatformCapabilities.builder().add(LOADED_MODS, snapshot).build());
    }

    private static void requireText(String value, String field) {
        if (Objects.requireNonNull(value, field).isBlank()) {
            throw new IllegalArgumentException("Blank mod " + field);
        }
    }
}
