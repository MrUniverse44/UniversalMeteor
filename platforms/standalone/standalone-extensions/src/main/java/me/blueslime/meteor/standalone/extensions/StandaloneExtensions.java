package me.blueslime.meteor.standalone.extensions;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.extensions.loader.LoaderLimits;
import me.blueslime.meteor.extensions.runtime.RuntimeOptions;
import me.blueslime.meteor.standalone.core.StandaloneFeature;
import java.nio.file.Path;
import java.util.*;

/**
 * Optional extension host feature. Explicit artifact manifest, never autoexecutes arbitrary folder
 * contents.
 */
public final class StandaloneExtensions {
    public static final NamespacedKey ID = NamespacedKey.parse("meteor:standalone-extensions");

    private StandaloneExtensions() {}

    public record Options(
        Map<NamespacedKey, Path> initial,
        Set<String> sharedPackages,
        LoaderLimits loader,
        RuntimeOptions runtime
    ) {
        public Options {
            initial = Map.copyOf(initial);
            sharedPackages = Set.copyOf(sharedPackages);
            Objects.requireNonNull(loader);
            Objects.requireNonNull(runtime);
        }

        public static Options defaults() {
            return new Options(
                Map.of(),
                Set.of(),
                LoaderLimits.defaults(),
                RuntimeOptions.defaults()
            );
        }

        public Options withInitial(Map<NamespacedKey, Path> values) {
            return new Options(values, sharedPackages, loader, runtime);
        }

        public Options withSharedPackages(Set<String> values) {
            return new Options(initial, values, loader, runtime);
        }
    }

    public static StandaloneFeature feature(Options options, NamespacedKey... dependencies) {
        Objects.requireNonNull(options);
        return StandaloneFeature.of(
            ID,
            context -> new StandaloneExtensionManager(context, options),
            dependencies
        );
    }

    public static StandaloneFeature feature(NamespacedKey... dependencies) {
        return feature(Options.defaults(), dependencies);
    }
}
