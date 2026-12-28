package me.blueslime.meteor.bukkit.extensions;

import me.blueslime.meteor.bukkit.core.BukkitEvents;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.extensions.loader.*;
import me.blueslime.meteor.extensions.runtime.*;
import me.blueslime.meteor.extensions.runtime.host.MountedExtensions;
import me.blueslime.meteor.platforms.runtime.host.*;
import java.nio.file.Path;
import java.util.*;

/** Optional JAR mapping for a classic Bukkit/Paper host. Explicit trusted local artifacts only. */
public final class BukkitExtensions {
    public static final NamespacedKey ID = NamespacedKey.parse("meteor:bukkit-extensions");

    private BukkitExtensions() {}

    public static HostFeature feature(
        ClassLoader parent,
        Map<NamespacedKey, Path> initial,
        Set<String> shared
    ) {
        return feature(parent, initial, shared, List.of(), List.of());
    }

    /** Explicit borrowed host provider, never scan or redefine an installed plugin JAR. */
    public static ClassProvider hostProvider(
        org.bukkit.plugin.Plugin plugin,
        Set<String> exportedPackages
    ) {
        Objects.requireNonNull(plugin);
        if (!plugin.isEnabled()) {
            throw new IllegalArgumentException("Host plugin must be enabled");
        }
        return ClassProvider.host(
            plugin.getName(),
            plugin.getClass().getClassLoader(),
            exportedPackages
        );
    }

    public static HostFeature feature(
        ClassLoader parent,
        Map<NamespacedKey, Path> initial,
        Set<String> shared,
        List<ClassProvider> providers,
        List<String> legacyFallbackHosts
    ) {
        Objects.requireNonNull(parent);
        var inputs = Map.copyOf(initial);
        var packages = new HashSet<>(shared);
        var approvedProviders = List.copyOf(providers);
        var fallbacks = List.copyOf(legacyFallbackHosts);
        packages.add("me.blueslime.meteor.bukkit.core");
        packages.add("org.bukkit");
        var exported = Set.copyOf(packages);
        return HostFeature.of(
            ID,
            ctx -> {
                var env = new LoadEnvironment(
                    ctx.platform().descriptor().type().id(),
                    ctx.meteorVersion(),
                    parent,
                    exported,
                    approvedProviders,
                    fallbacks
                );
                var mount = new MountedExtensions(
                    ctx.dataDirectory(),
                    env,
                    LoaderLimits.defaults(),
                    new RuntimeOptions(
                        ctx.options().drainTimeout(),
                        me.blueslime.meteor.core.lifecycle.LifecycleTimeouts.DEFAULT
                    ),
                    ctx.io(),
                    ctx.timers(),
                    ctx.events(),
                    ctx.services()
                );
                me.blueslime.meteor.container.api.RegistrationHandle<MountedExtensions> registration;
                try {
                    registration = ctx.services().register(MountedExtensions.class, mount);
                } catch (RuntimeException ex) {
                    try {
                        mount.close();
                    } catch (Exception cleanup) {
                        ex.addSuppressed(cleanup);
                    }
                    throw ex;
                }
                return new HostFeature.Session() {
                    public void start() throws Exception {
                        if (!inputs.isEmpty()) {
                            var report = mount.installAll(inputs);
                            if (!report.successful()) {
                                throw new IllegalStateException(report.toString());
                            }
                        }
                    }

                    public void quiesce() {
                        mount.quiesce();
                    }

                    public void close() throws Exception {
                        mount.close();
                        registration.close();
                    }
                };
            },
            BukkitEvents.ID
        );
    }

    public static HostFeature feature(ClassLoader parent) {
        return feature(parent, Map.of(), Set.of());
    }
}
