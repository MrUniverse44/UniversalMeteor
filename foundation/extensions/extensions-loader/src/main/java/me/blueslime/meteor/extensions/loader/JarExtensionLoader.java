package me.blueslime.meteor.extensions.loader;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Objects;

import static me.blueslime.meteor.extensions.loader.ExtensionLoadException.Reason.*;

/**
 * Stage incoming bytes separately from opening fresh generations. No lifecycle or automatic
 * activation.
 */
public final class JarExtensionLoader {
    private final Path stagingRoot;
    private final LoaderLimits limits;

    public JarExtensionLoader(Path stagingRoot, LoaderLimits limits) {
        this.stagingRoot = Objects.requireNonNull(stagingRoot).toAbsolutePath().normalize();
        this.limits = Objects.requireNonNull(limits);
    }

    public StagedJar stage(Path incoming) throws IOException {
        return JarStager.stage(stagingRoot, Objects.requireNonNull(incoming), limits);
    }

    /**
     * Opens from validated bytes and links modern entrypoints without running their static
     * initializers.
     */
    public LoadedJar open(StagedJar artifact, LoadEnvironment environment) throws IOException {
        Objects.requireNonNull(artifact);
        Objects.requireNonNull(environment);
        artifact.retain();
        LoadedJar generation = null;
        try {
            if (!JarStager.fingerprint(artifact.path(), limits.archiveBytes())
                .equals(artifact.fingerprint())) {
                throw new ExtensionLoadException(
                    INVALID_ARTIFACT,
                    "Staged JAR has changed: " + artifact.fingerprint().sha256()
                );
            }
            // A staged artifact may originate from another loader with looser limits.
            // Revalidate before opening to enforce this loader's limits and current effective view.
            if (!JarInspector.inspect(artifact.path(), limits).equals(artifact.inspection())) {
                throw new ExtensionLoadException(
                    INVALID_ARTIFACT,
                    "Staged metadata no longer matches"
                );
            }
            var routes = ClassRoutes.resolve(artifact.inspection(), environment);
            var loader = new ExtensionClassLoader(artifact.path().toUri().toURL(), routes);
            generation = new LoadedJar(artifact, loader);
            generation.preflightModern();
            return generation;
        } catch (IOException | RuntimeException | Error failure) {
            if (generation == null) {
                artifact.release();
            } else {
                try {
                    generation.close();
                } catch (IOException | RuntimeException cleanup) {
                    failure.addSuppressed(cleanup);
                }
            }
            throw failure;
        }
    }
}
