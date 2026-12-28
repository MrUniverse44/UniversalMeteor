package me.blueslime.meteor.platforms.runtime.host;

import java.io.IOException;
import java.io.InputStream;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.util.Objects;

/**
 * Resource and directory helpers for a trusted plugin's data directory. Rejects traversal and
 * existing symbolic links. Not a sandbox against concurrent hostile filesystem writers.
 */
public final class ProjectPaths {
    @FunctionalInterface
    public interface Resources {
        /** Return a fresh stream per call, or null if missing. */
        InputStream open(String name) throws IOException;
    }

    private final Path root;
    private final int maxResourceBytes;

    public ProjectPaths(Path root) throws IOException {
        this(root, 8 * 1024 * 1024);
    }

    public ProjectPaths(Path root, int maxResourceBytes) throws IOException {
        this.root = Files.createDirectories(Objects.requireNonNull(root).toAbsolutePath()).toRealPath();
        if (maxResourceBytes < 1 || maxResourceBytes > 64 * 1024 * 1024) {
            throw new IllegalArgumentException("Invalid resource byte limit");
        }
        this.maxResourceBytes = maxResourceBytes;
    }

    public Path root() {
        return root;
    }

    public Path resolve(String relative) throws IOException {
        return resolve(Path.of(relative));
    }

    public Path resolve(Path relative) throws IOException {
        Objects.requireNonNull(relative);
        if (relative.isAbsolute() || relative.getNameCount() == 0) {
            throw new IOException("Expected relative project path");
        }
        Path current = root;
        for (Path part : relative) {
            String segment = part.toString();
            if (segment.isBlank() || segment.equals(".") || segment.equals("..")) {
                throw new IOException("Invalid project path segment");
            }
            current = current.resolve(part);
            if (Files.isSymbolicLink(current)) {
                throw new IOException("Symbolic link in project path");
            }
        }
        if (!current.normalize().startsWith(root)) {
            throw new IOException("Project path escapes root");
        }
        return current;
    }

    public Path directory(Path relative) throws IOException {
        return Files.createDirectories(resolve(relative));
    }

    /**
     * Preserve the original resource bytes, formatting and comments, never overwrite an existing
     * file.
     */
    public boolean install(Path destination, String resource, Resources source) throws IOException {
        Objects.requireNonNull(source);
        // Resource names are portable slash-separated paths, never arbitrary classloader URLs.
        if (resource == null
            || resource.startsWith("/")
            || resource.contains("\\")
            || java.util.Arrays.stream(resource.split("/", -1))
                .anyMatch(s -> s.isBlank() || s.equals(".") || s.equals(".."))) {
            throw new IllegalArgumentException("Invalid resource name");
        }
        Path target = resolve(destination);
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            if (!Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("Resource destination is not a regular file");
            }
            return false;
        }
        Path parent = Files.createDirectories(target.getParent());
        Path temporary = Files.createTempFile(parent, ".meteor-resource-", ".tmp");
        boolean committed = false;
        try {
            try (InputStream input = source.open(resource)) {
                if (input == null) {
                    throw new IOException("Missing project resource: " + resource);
                }
                try (var output = Files.newOutputStream(temporary)) {
                    byte[] buffer = new byte[8192];
                    long total = 0;
                    for (int read; (read = input.read(buffer)) != -1;) {
                        total += read;
                        if (total > maxResourceBytes) {
                            throw new IOException("Project resource byte limit exceeded");
                        }
                        output.write(buffer, 0, read);
                    }
                }
            }
            try (var channel = FileChannel.open(temporary, StandardOpenOption.WRITE)) {
                channel.force(true);
            }
            resolve(destination); // recheck existing path components immediately before publication
            try {
                Files.createLink(target, temporary);
            } catch (FileAlreadyExistsException race) {
                if (!Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) {
                    throw new IOException("Resource destination is not a regular file", race);
                }
                return false;
            } catch (UnsupportedOperationException unsupported) {
                throw new IOException(
                    "Atomic no-clobber resource installation requires hard-link support",
                    unsupported
                );
            }
            committed = true;
            return true;
        } finally {
            try {
                Files.deleteIfExists(temporary);
            } catch (IOException cleanup) {
                if (!committed) {
                    throw cleanup;
                }
            }
        }
    }

    /**
     * The caller must supply a trusted plugin's resource loader, not one inferred from a global
     * registry.
     */
    public static Resources resources(ClassLoader loader) {
        Objects.requireNonNull(loader);
        return loader::getResourceAsStream;
    }
}
