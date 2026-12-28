package me.blueslime.meteor.minecraft.network.messaging;

import me.blueslime.meteor.core.api.NamespacedKey;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.*;
import java.util.*;

/**
 * Durable counter on an operator-provided local filesystem. A separate lock file serializes
 * acquisitions. The counter's new bytes are forced before atomic rename. Use a common authoritative
 * store, not independent copies, across active replicas.
 */
public final class FilePresenceEpochAuthority implements PresenceEpochAuthority {
    private static final Object[] STRIPES = new Object[64];

    static {
        Arrays.setAll(STRIPES, i -> new Object());
    }

    private final Path directory;

    public FilePresenceEpochAuthority(Path directory) {
        this.directory = Objects.requireNonNull(directory).toAbsolutePath().normalize();
        try {
            Files.createDirectories(this.directory);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot open presence epoch directory", e);
        }
    }

    @Override
    public long acquire(NamespacedKey node) {
        var data = path(node);
        synchronized (STRIPES[data.hashCode() & (STRIPES.length - 1)]) {
            return acquireLocked(data);
        }
    }

    private long acquireLocked(Path data) {
        Path lock = data.resolveSibling(data.getFileName() + ".lock");
        try (var channel = FileChannel.open(
            lock,
            StandardOpenOption.CREATE,
            StandardOpenOption.WRITE
        );
            var guard = channel.lock()) {
            long next = Math.incrementExact(read(data));
            Path temporary = Files.createTempFile(directory, "presence-epoch-", ".tmp");
            try {
                try (var out = FileChannel.open(
                    temporary,
                    StandardOpenOption.WRITE,
                    StandardOpenOption.TRUNCATE_EXISTING
                )) {
                    var bytes = ByteBuffer.wrap(
                        Long.toString(next).getBytes(StandardCharsets.US_ASCII)
                    );
                    while (bytes.hasRemaining()) {
                        out.write(bytes);
                    }
                    out.force(true);
                }
                Files.move(
                    temporary,
                    data,
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING
                );
                // POSIX directory fsync strengthens power-loss durability. Some filesystems
                // (notably Windows) cannot open directories as channels. Atomic rename still
                // protects against partial writes/process interruption.
                try (var dir = FileChannel.open(directory, StandardOpenOption.READ)) {
                    dir.force(true);
                } catch (UnsupportedOperationException | AccessDeniedException ignored) {}
            } finally {
                Files.deleteIfExists(temporary);
            }
            return next;
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot persist presence fencing epoch", e);
        }
    }

    @Override
    public boolean current(NamespacedKey node, long epoch) {
        if (epoch < 1) {
            return false;
        }
        try {
            return read(path(node)) == epoch;
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read presence fencing epoch", e);
        }
    }

    private long read(Path data) throws IOException {
        BasicFileAttributes attributes;
        try {
            attributes = Files.readAttributes(
                data,
                BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS
            );
        } catch (NoSuchFileException absent) {
            return 0;
        }
        if (!attributes.isRegularFile() || attributes.size() > 19) {
            throw new IOException("Invalid presence epoch file");
        }
        String text = Files.readString(data, StandardCharsets.US_ASCII);
        if (!text.matches("[1-9][0-9]{0,18}")) {
            throw new IOException("Malformed presence epoch file");
        }
        try {
            return Long.parseLong(text);
        } catch (NumberFormatException ex) {
            throw new IOException("Presence epoch exceeds range", ex);
        }
    }

    private Path path(NamespacedKey node) {
        Objects.requireNonNull(node);
        try {
            return directory.resolve(
                HexFormat.of()
                    .formatHex(
                        MessageDigest.getInstance("SHA-256")
                            .digest(
                                node.toString()
                                    .getBytes(
                                        StandardCharsets.UTF_8
                                    )
                            )
                    )
                    + ".epoch"
            );
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }
}
