package me.blueslime.meteor.velocity.extensions;

import com.velocitypowered.api.plugin.PluginContainer;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.extensions.loader.*;
import me.blueslime.meteor.extensions.runtime.RuntimeOptions;
import me.blueslime.meteor.extensions.runtime.host.MountedExtensions;
import me.blueslime.meteor.platforms.runtime.host.*;
import me.blueslime.meteor.velocity.core.VelocityEvents;
import java.nio.file.Path;
import java.util.*;

/** Explicit named local trusted artifacts and explicitly exported installed plugin contracts. */
public final class VelocityExtensions {
    public static final NamespacedKey ID = NamespacedKey.parse("meteor:velocity-extensions");

    private VelocityExtensions() {}

    public static ClassProvider hostProvider(PluginContainer plugin, Set<String> exported) {
        var instance = plugin.getInstance()
            .orElseThrow(
                () -> new IllegalArgumentException(
                    "Plugin instance not available"
                )
            );
        return ClassProvider.host(
            plugin.getDescription().getId(),
            instance.getClass().getClassLoader(),
            exported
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
        packages.add("com.velocitypowered.api");
        packages.add("net.kyori.adventure");
        var exports = Set.copyOf(packages);
        var approved = List.copyOf(providers);
        var fallbacks = List.copyOf(legacyFallbackHosts);
        return HostFeature.of(
            ID,
            ctx -> {
                var env = new LoadEnvironment(
                    "velocity",
                    ctx.meteorVersion(),
                    parent,
                    exports,
                    approved,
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
                } catch (RuntimeException failure) {
                    try {
                        mount.close();
                    } catch (Exception cleanup) {
                        failure.addSuppressed(cleanup);
                    }
                    throw failure;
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
            VelocityEvents.ID
        );
    }

    public static HostFeature feature(ClassLoader parent) {
        return feature(parent, Map.of(), Set.of(), List.of(), List.of());
    }
}
