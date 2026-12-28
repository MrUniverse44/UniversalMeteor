package me.blueslime.meteor.standalone.core;

import java.io.IOException;
import java.nio.channels.*;
import java.nio.file.*;
import java.util.Objects;

/**
 * Per-host directory and exclusive cooperating-process lease. Root is canonical. Relative paths may
 * not traverse outside it or through existing symbolic links. This is local administration hygiene,
 * not an untrusted Java sandbox.
 */
public final class StandalonePaths implements AutoCloseable {
    private final Path root;
    private final FileChannel channel;
    private final FileLock lock;

    private StandalonePaths(Path root, FileChannel channel, FileLock lock) {
        this.root = root;
        this.channel = channel;
        this.lock = lock;
    }

    public static StandalonePaths acquire(Path requested) throws IOException {
        var root = Files.createDirectories(Objects.requireNonNull(requested).toAbsolutePath())
            .toRealPath();
        var marker = root.resolve(".meteor.lock");
        if (Files.isSymbolicLink(marker)) {
            throw new IOException("Host lock must not be symbolic link");
        }
        var channel = FileChannel.open(
            marker,
            StandardOpenOption.CREATE,
            StandardOpenOption.WRITE,
            LinkOption.NOFOLLOW_LINKS
        );
        try {
            FileLock lock;
            try {
                lock = channel.tryLock();
            } catch (OverlappingFileLockException ex) {
                throw new IOException("Standalone directory already active: " + root, ex);
            }
            if (lock == null) {
                throw new IOException("Standalone directory already active: " + root);
            }
            return new StandalonePaths(root, channel, lock);
        } catch (IOException | RuntimeException ex) {
            try {
                channel.close();
            } catch (IOException cleanup) {
                ex.addSuppressed(cleanup);
            }
            throw ex;
        }
    }

    public Path root() {
        return root;
    }

    public Path resolve(Path relative) throws IOException {
        Objects.requireNonNull(relative);
        if (relative.isAbsolute() || relative.getNameCount() == 0) {
            throw new IOException("Expected relative host path");
        }
        Path current = root;
        for (var part : relative) {
            String value = part.toString();
            if (value.equals("..") || value.equals(".") || value.isBlank()) {
                throw new IOException("Invalid host path segment");
            }
            current = current.resolve(part);
            if (Files.isSymbolicLink(current)) {
                throw new IOException("Symbolic links are not supported: " + current);
            }
        }
        if (!current.normalize().startsWith(root)) {
            throw new IOException("Host path escapes directory");
        }
        return current;
    }

    public Path resolve(String relative) throws IOException {
        return resolve(Path.of(relative));
    }

    public Path directory(String relative) throws IOException {
        return Files.createDirectories(resolve(relative));
    }

    @Override
    public void close() throws IOException {
        try {
            if (lock.isValid()) {
                lock.release();
            }
        } finally {
            channel.close();
        }
        // Keep the marker inode. Deleting it creates a race with the next host.
    }
}
