package me.blueslime.meteor.extensions.loader;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.extensions.api.Extension;
import java.io.IOException;
import java.lang.reflect.Modifier;
import java.util.*;

import static me.blueslime.meteor.extensions.loader.ExtensionLoadException.Reason.*;

/** One fresh artifact loader generation, shared by all entrypoints of the JAR. */
public final class LoadedJar implements AutoCloseable {
    private static final String LEGACY_BASE = "me.blueslime.meteor.modules.api.api.PlatformModule";
    private final UUID generation = UUID.randomUUID();
    private final StagedJar artifact;
    private ExtensionClassLoader loader;
    private final Set<String> leases = new HashSet<>();
    private boolean sealed;

    LoadedJar(StagedJar artifact, ExtensionClassLoader loader) {
        this.artifact = artifact;
        this.loader = loader;
    }

    public UUID generation() {
        return generation;
    }

    public ArtifactFingerprint fingerprint() {
        return artifact.fingerprint();
    }

    public JarInspection inspection() {
        return artifact.inspection();
    }

    public synchronized int activeLeases() {
        return leases.size();
    }

    public synchronized boolean isClosed() {
        return loader == null;
    }

    /** Borrowed classloader for dependency wiring. A consumer must hold an appropriate lease. */
    public synchronized ClassLoader classLoader() {
        return requireOpen();
    }

    synchronized void preflightModern() {
        var active = requireOpen();
        for (var spec : inspection().extensions()) {
            modernType(active, spec.entrypoint());
        }
    }

    public synchronized EntrypointLease acquire(NamespacedKey id) {
        var active = requireOpen();
        var spec = inspection().extensions().stream()
            .filter(d -> d.id().equals(id))
            .findFirst()
            .orElseThrow(
                () -> new IllegalArgumentException(
                    "Unknown modern entrypoint: " + id
                )
            );
        String key = "modern:" + id;
        if (leases.contains(key)) {
            throw new IllegalStateException("Entrypoint already leased: " + id);
        }
        var type = modernType(active, spec.entrypoint());
        leases.add(key);
        return new EntrypointLease(this, key, type, active, false);
    }

    /**
     * Legacy metadata can be inspected without a bridge. Activation needs the canonical legacy base
     * in the host.
     */
    public synchronized EntrypointLease acquireLegacy(String id) {
        var active = requireOpen();
        var spec = inspection().legacy().stream()
            .filter(d -> d.id().equals(id))
            .findFirst()
            .orElseThrow(
                () -> new IllegalArgumentException(
                    "Unknown legacy entrypoint: " + id
                )
            );
        String key = "legacy:" + id;
        if (leases.contains(key)) {
            throw new IllegalStateException("Legacy entrypoint already leased: " + id);
        }
        try {
            var base = active.getParent().loadClass(LEGACY_BASE);
            var type = Class.forName(spec.entrypoint(), false, active);
            requireConcrete(active, type, false);
            if (!base.isAssignableFrom(type)) {
                throw new IllegalArgumentException(
                    "Not a legacy PlatformModule: " + spec.entrypoint()
                );
            }
            leases.add(key);
            return new EntrypointLease(this, key, type, active, true);
        } catch (ReflectiveOperationException | LinkageError | RuntimeException ex) {
            throw new ExtensionLoadException(
                LINKAGE,
                "Cannot link legacy entrypoint "
                    + spec.entrypoint()
                    + "; legacy host bridge required",
                ex
            );
        }
    }

    private static Class<? extends Extension> modernType(ExtensionClassLoader loader, String name) {
        try {
            Class<?> type = Class.forName(name, false, loader);
            requireConcrete(loader, type, true);
            var extensionType = type.asSubclass(Extension.class);
            extensionType.getConstructor(); // public no-arg. No class initialization
            return extensionType;
        } catch (ReflectiveOperationException | LinkageError | RuntimeException ex) {
            throw new ExtensionLoadException(LINKAGE, "Cannot link modern entrypoint: " + name, ex);
        }
    }

    private static void requireConcrete(
        ExtensionClassLoader loader,
        Class<?> type,
        boolean requirePublic
    ) {
        int modifiers = type.getModifiers();
        if (type.getClassLoader() != loader
            || requirePublic && !Modifier.isPublic(modifiers)
            || Modifier.isAbstract(modifiers)
            || type.isInterface()
            || type.isEnum()) {
            throw new IllegalArgumentException(
                "Entrypoint must be a concrete local class with required visibility: "
                    + type.getName()
            );
        }
    }

    private ExtensionClassLoader requireOpen() {
        if (sealed || loader == null) {
            throw new ExtensionLoadException(CLOSED, "Loader generation sealed: " + generation);
        }
        return loader;
    }

    synchronized void release(String key) {
        if (!leases.remove(key)) {
            throw new IllegalStateException("Unbalanced entrypoint lease: " + key);
        }
    }

    /**
     * Seals admission and refuses unsafe closure until all entrypoint leases retire. Retry
     * explicitly.
     */
    @Override
    public synchronized void close() throws IOException {
        sealed = true;
        if (loader == null) {
            return;
        }
        if (!leases.isEmpty()) {
            throw new IllegalStateException(
                "Cannot close generation with active leases: " + leases
            );
        }
        loader.close(); // on failure retain ownership and permit retry
        loader = null;
        artifact.release();
    }
}
