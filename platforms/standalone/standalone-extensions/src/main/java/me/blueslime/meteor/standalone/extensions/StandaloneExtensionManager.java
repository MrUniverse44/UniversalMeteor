package me.blueslime.meteor.standalone.extensions;

import me.blueslime.meteor.container.api.RegistrationHandle;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.extensions.loader.*;
import me.blueslime.meteor.extensions.runtime.*;
import me.blueslime.meteor.standalone.core.*;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;

/**
 * Trusted local artifact administration. Input JARs stay untouched. Each host has its own staging
 * directory.
 */
public final class StandaloneExtensionManager implements StandaloneFeature.Session {
    private final StandaloneContext context;
    private final StandaloneExtensions.Options options;
    private final Path inputDirectory, stagingDirectory;
    private final ExtensionRuntime runtime;
    private final RegistrationHandle<StandaloneExtensionManager> registration;
    private volatile boolean accepting = true, quiesced;

    StandaloneExtensionManager(StandaloneContext context, StandaloneExtensions.Options options)
        throws IOException {
        this.context = context;
        this.options = options;
        inputDirectory = context.paths().directory("extensions");
        var data = context.paths().directory("extension-data");
        stagingDirectory = Files.createTempDirectory(
            context.paths().directory(".meteor-stage"),
            "activation-"
        );
        ExtensionRuntime created = null;
        try {
            var shared = new HashSet<String>(options.sharedPackages());
            shared.add("me.blueslime.meteor.standalone.events");
            var environment = new LoadEnvironment(
                "standalone",
                context.meteorVersion(),
                StandaloneExtensionManager.class.getClassLoader(),
                shared,
                List.of(),
                List.of()
            );
            created = new ExtensionRuntime(
                new JarExtensionLoader(stagingDirectory, options.loader()),
                environment,
                data,
                context.io(),
                context.timers(),
                context.events().integrationBus(),
                context.services(),
                options.runtime()
            );
            runtime = created;
            registration = context.services().register(StandaloneExtensionManager.class, this);
        } catch (IOException | RuntimeException failure) {
            if (created != null) {
                try {
                    created.close();
                } catch (RuntimeException cleanup) {
                    failure.addSuppressed(cleanup);
                }
            }
            try {
                Files.deleteIfExists(stagingDirectory);
            } catch (IOException cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }

    @Override
    public void start() throws IOException {
        if (options.initial().isEmpty()) {
            return;
        }
        var result = installAll(options.initial());
        if (!result.successful()) {
            throw new IllegalStateException("Initial extension installation failed: " + result);
        }
    }

    public Path inputDirectory() {
        return inputDirectory;
    }

    public Map<NamespacedKey, ArtifactSnapshot> snapshots() {
        return runtime.snapshots();
    }

    public Optional<NamespacedKey> pendingRecovery() {
        return runtime.pendingRecovery();
    }

    private Path resolveJar(Path relative) throws IOException {
        Objects.requireNonNull(relative);
        if (relative.isAbsolute()
            || !relative.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".jar")) {
            throw new IOException("Expected a relative JAR in the extensions directory");
        }
        var path = context.paths().resolve(Path.of("extensions").resolve(relative));
        if (!path.startsWith(inputDirectory)
            || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Extension JAR not found: " + relative);
        }
        return path;
    }

    private OperationReport sealed(String operation, NamespacedKey id) {
        return new OperationReport(
            operation,
            id,
            OperationReport.Outcome.REJECTED,
            List.of("Standalone extension admission sealed")
        );
    }

    public OperationReport install(NamespacedKey id, Path relative) throws IOException {
        return accepting ? runtime.install(id, resolveJar(relative)) : sealed("install", id);
    }

    public OperationReport installAll(Map<NamespacedKey, Path> relative) throws IOException {
        if (!accepting) {
            return sealed("install-all", null);
        }
        var files = new LinkedHashMap<NamespacedKey, Path>();
        for (var entry : relative.entrySet()) {
            files.put(entry.getKey(), resolveJar(entry.getValue()));
        }
        return runtime.installAll(files);
    }

    public OperationReport update(NamespacedKey id, Path relative) throws IOException {
        return accepting ? runtime.update(id, resolveJar(relative)) : sealed("update", id);
    }

    public OperationReport reload(NamespacedKey id) {
        return accepting ? runtime.reload(id) : sealed("reload", id);
    }

    public OperationReport enable(NamespacedKey id) {
        return accepting ? runtime.enable(id) : sealed("enable", id);
    }

    public OperationReport disable(NamespacedKey id, boolean cascade) {
        return accepting ? runtime.disable(id, cascade) : sealed("disable", id);
    }

    public OperationReport unload(NamespacedKey id, boolean cascade) {
        return accepting ? runtime.unload(id, cascade) : sealed("unload", id);
    }

    public OperationReport recover(NamespacedKey id) {
        return accepting ? runtime.recover(id) : sealed("recover", id);
    }

    @Override
    public void quiesce() {
        accepting = false;
        if (!quiesced) {
            var report = runtime.shutdown();
            if (!report.successful()) {
                throw new IllegalStateException("Extension retirement incomplete: " + report);
            }
            quiesced = true;
        }
    }

    @Override
    public void close() throws IOException {
        quiesce();
        registration.close();
        // Runtime has released its owned archives. Never recursively delete arbitrary files.
        Files.deleteIfExists(stagingDirectory);
    }
}
