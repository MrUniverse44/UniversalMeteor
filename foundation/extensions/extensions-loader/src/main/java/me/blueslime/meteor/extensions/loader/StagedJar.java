package me.blueslime.meteor.extensions.loader;

import java.io.IOException;
import java.nio.file.*;
import java.util.Objects;

/** Owns a private immutable-by-contract copy. May be reopened for a fresh generation. */
public final class StagedJar implements AutoCloseable {
    private final Path path;
    private final ArtifactFingerprint fingerprint;
    private final JarInspection inspection;
    private int users;
    private boolean sealed;
    private boolean deleted;

    StagedJar(Path path, ArtifactFingerprint fingerprint, JarInspection inspection) {
        this.path = Objects.requireNonNull(path);
        this.fingerprint = Objects.requireNonNull(fingerprint);
        this.inspection = Objects.requireNonNull(inspection);
    }

    public ArtifactFingerprint fingerprint() {
        return fingerprint;
    }

    public JarInspection inspection() {
        return inspection;
    }

    /** Diagnostic path: callers must never modify these staged bytes. */
    public Path path() {
        return path;
    }

    public synchronized int openGenerations() {
        return users;
    }

    public synchronized boolean isClosed() {
        return deleted;
    }

    synchronized void retain() {
        if (sealed) {
            throw new ExtensionLoadException(
                ExtensionLoadException.Reason.CLOSED,
                "Staged JAR sealed: " + fingerprint.sha256()
            );
        }
        users++;
    }

    synchronized void release() {
        if (users <= 0) {
            throw new IllegalStateException("Unbalanced staged JAR lease");
        }
        users--;
    }

    /**
     * Seal new generations. Deletion is forbidden while any generation owns the artifact. Retry
     * after retirement.
     */
    @Override
    public synchronized void close() throws IOException {
        sealed = true;
        if (deleted) {
            return;
        }
        if (users != 0) {
            throw new IllegalStateException("Staged JAR still has " + users + " open generations");
        }
        Files.deleteIfExists(path);
        Files.deleteIfExists(path.getParent());
        deleted = true;
    }
}
