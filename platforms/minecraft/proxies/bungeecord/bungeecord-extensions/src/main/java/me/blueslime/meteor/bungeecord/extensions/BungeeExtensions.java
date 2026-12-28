package me.blueslime.meteor.bungeecord.extensions;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.extensions.loader.*;
import me.blueslime.meteor.extensions.runtime.*;
import me.blueslime.meteor.extensions.runtime.host.MountedExtensions;
import me.blueslime.meteor.platforms.runtime.host.*;
import net.md_5.bungee.api.plugin.Plugin;
import java.nio.file.Path;
import java.util.*;

public final class BungeeExtensions {
    public static final NamespacedKey ID = NamespacedKey.parse("meteor:bungee-extensions");

    private BungeeExtensions() {}

    public static HostFeature feature(
        ClassLoader parent,
        Map<NamespacedKey, Path> initial,
        Set<String> shared,
        NamespacedKey... dependencies
    ) {
        var inputs = Map.copyOf(initial);
        var packages = new HashSet<>(shared);
        packages.add("net.md_5.bungee.api");
        var exports = Set.copyOf(packages);
        return HostFeature.of(
            ID,
            ctx -> {
                var mount = new MountedExtensions(
                    ctx.dataDirectory(),
                    new LoadEnvironment(
                        "bungeecord",
                        ctx.meteorVersion(),
                        parent,
                        exports,
                        List.of(),
                        List.of()
                    ),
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
                var registration = ctx.services().register(MountedExtensions.class, mount);
                return new HostFeature.Session() {
                    public void start() throws Exception {
                        if (!inputs.isEmpty()) {
                            var r = mount.installAll(inputs);
                            if (!r.successful()) {
                                throw new IllegalStateException(r.toString());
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
            dependencies
        );
    }

    public static ClassProvider hostProvider(Plugin plugin, Set<String> exports) {
        return ClassProvider.host(
            plugin.getDescription().getName(),
            plugin.getClass().getClassLoader(),
            exports
        );
    }
}
