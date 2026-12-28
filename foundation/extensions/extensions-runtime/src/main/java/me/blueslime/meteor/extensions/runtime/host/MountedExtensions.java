package me.blueslime.meteor.extensions.runtime.host;

import me.blueslime.meteor.container.api.ServiceResolver;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.core.concurrency.TaskExecutor;
import me.blueslime.meteor.core.events.EventBus;
import me.blueslime.meteor.core.time.TimerScheduler;
import me.blueslime.meteor.extensions.loader.*;
import me.blueslime.meteor.extensions.runtime.*;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;

/**
 * SDK-free local administration shared by native adapters. Explicit trusted JAR input, not
 * auto-discovery.
 */
public final class MountedExtensions implements AutoCloseable {
    private final Path input, stage, data;
    private final ExtensionRuntime runtime;
    private volatile boolean accepting = true, retired;

    public MountedExtensions(
        Path hostRoot,
        LoadEnvironment environment,
        LoaderLimits loader,
        RuntimeOptions options,
        TaskExecutor workers,
        TimerScheduler timers,
        EventBus bus,
        ServiceResolver host
    )
        throws IOException {
        Path root = Files.createDirectories(hostRoot.toAbsolutePath()).toRealPath();
        input = directory(root, "extensions");
        data = directory(root, "extension-data");
        stage = Files.createTempDirectory(directory(root, ".meteor-stage"), "native-");
        try {
            runtime = new ExtensionRuntime(
                new JarExtensionLoader(stage, loader),
                environment,
                data,
                workers,
                timers,
                bus,
                host,
                options
            );
        } catch (IOException | RuntimeException ex) {
            try {
                Files.deleteIfExists(stage);
            } catch (IOException cleanup) {
                ex.addSuppressed(cleanup);
            }
            throw ex;
        }
    }

    private static Path directory(Path root, String child) throws IOException {
        var result = root.resolve(child);
        if (Files.isSymbolicLink(result)) {
            throw new IOException("Symbolic link directory: " + result);
        }
        return Files.createDirectories(result);
    }

    private Path jar(Path relative) throws IOException {
        Objects.requireNonNull(relative);
        if (relative.isAbsolute()
            || relative.getFileName() == null
            || !relative.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".jar")) {
            throw new IOException("Expected relative trusted JAR under extensions");
        }
        Path candidate = input;
        for (var part : relative) {
            if (part.toString().equals("..") || part.toString().equals(".")) {
                throw new IOException("Invalid extension path");
            }
            candidate = candidate.resolve(part);
            if (Files.isSymbolicLink(candidate)) {
                throw new IOException("Symbolic link extension path");
            }
        }
        if (!Files.isRegularFile(candidate, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Missing extension JAR: " + relative);
        }
        return candidate;
    }

    private OperationReport sealed(String op, NamespacedKey id) {
        return new OperationReport(
            op,
            id,
            OperationReport.Outcome.REJECTED,
            List.of("Extension admission sealed")
        );
    }

    public Path inputDirectory() {
        return input;
    }

    public Map<NamespacedKey, ArtifactSnapshot> snapshots() {
        return runtime.snapshots();
    }

    public Optional<NamespacedKey> pendingRecovery() {
        return runtime.pendingRecovery();
    }

    public OperationReport install(NamespacedKey id, Path file) throws IOException {
        return accepting ? runtime.install(id, jar(file)) : sealed("install", id);
    }

    public OperationReport installAll(Map<NamespacedKey, Path> paths) throws IOException {
        if (!accepting) {
            return sealed("install-all", null);
        }
        var resolved = new LinkedHashMap<NamespacedKey, Path>();
        for (var e : paths.entrySet()) {
            resolved.put(e.getKey(), jar(e.getValue()));
        }
        return runtime.installAll(resolved);
    }

    public OperationReport update(NamespacedKey id, Path file) throws IOException {
        return accepting ? runtime.update(id, jar(file)) : sealed("update", id);
    }

    public OperationReport reload(NamespacedKey id) {
        return accepting ? runtime.reload(id) : sealed("reload", id);
    }

    public OperationReport unload(NamespacedKey id, boolean cascade) {
        return accepting ? runtime.unload(id, cascade) : sealed("unload", id);
    }

    public OperationReport enable(NamespacedKey id) {
        return accepting ? runtime.enable(id) : sealed("enable", id);
    }

    public OperationReport disable(NamespacedKey id, boolean cascade) {
        return accepting ? runtime.disable(id, cascade) : sealed("disable", id);
    }

    public OperationReport recover(NamespacedKey id) {
        return accepting ? runtime.recover(id) : sealed("recover", id);
    }

    public void quiesce() {
        accepting = false;
        if (!retired) {
            var report = runtime.shutdown();
            if (!report.successful()) {
                throw new IllegalStateException("Extension retirement blocked: " + report);
            }
            retired = true;
        }
    }

    @Override
    public void close() throws IOException {
        quiesce();
        Files.deleteIfExists(stage);
    }
}
