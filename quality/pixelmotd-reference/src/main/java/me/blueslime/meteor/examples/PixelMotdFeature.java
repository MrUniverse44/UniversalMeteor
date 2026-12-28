package me.blueslime.meteor.examples;

import me.blueslime.meteor.configuration.api.ReloadResult;
import me.blueslime.meteor.configuration.runtime.ConfigurationHandle;
import me.blueslime.meteor.configuration.yaml.YamlFiles;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.minecraft.players.api.PlayerDirectory;
import me.blueslime.meteor.minecraft.status.refresh.StatusRefresh;
import me.blueslime.meteor.platforms.api.scheduler.ExecutionTarget;
import me.blueslime.meteor.platforms.configuration.ProjectConfigurations;
import me.blueslime.meteor.platforms.runtime.host.HostFeature;
import me.blueslime.meteor.platforms.runtime.host.HostContext;
import me.blueslime.meteor.platforms.runtime.host.ProjectPaths;

import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import java.util.function.Supplier;

/** Mount the same consumer on a native host with its chosen StatusPublisher and PlayerDirectory. */
public final class PixelMotdFeature {
    public static final NamespacedKey CONFIG = NamespacedKey.parse("pixelmotd:profiles");

    private PixelMotdFeature() {}

    @FunctionalInterface
    public interface ClusterFactory {
        Supplier<Optional<PixelMotdProfiles.ClusterPopulation>> create(HostContext context);
    }

    public static HostFeature feature(
        Duration interval,
        ExecutionTarget publication,
        NamespacedKey... adapterDependencies
    ) {
        return feature(interval, publication, ctx -> Optional::empty, adapterDependencies);
    }

    public static HostFeature feature(
        Duration interval,
        ExecutionTarget publication,
        ClusterFactory cluster,
        NamespacedKey... adapterDependencies
    ) {
        var dependencies = new LinkedHashSet<>(List.of(adapterDependencies));
        dependencies.add(ProjectConfigurations.FEATURE);
        return StatusRefresh.feature(
            ctx -> {
                var registry = ctx.services().require(ProjectConfigurations.class);
                var local = ctx.services().require(PlayerDirectory.class);
                var presence = cluster.create(ctx);
                var path = Path.of("pixelmotd.yml");
                registry.paths()
                    .install(
                        path,
                        "pixelmotd.yml",
                        ProjectPaths.resources(
                            PixelMotdFeature.class.getClassLoader()
                        )
                    );
                ConfigurationHandle<PixelMotdProfiles> config = registry.open(
                    CONFIG,
                    path,
                    PixelMotdProfiles.definition(),
                    YamlFiles::commentedSource
                );
                if (config.initialize().status() == ReloadResult.Status.REJECTED) {
                    throw new IllegalStateException(
                        "Invalid PixelMOTD profiles; see configuration validation"
                    );
                }
                return () -> config.snapshot().value().render(local.snapshot(), presence.get());
            },
            interval,
            publication,
            dependencies.toArray(NamespacedKey[]::new)
        );
    }
}
