package me.blueslime.meteor.configuration.runtime;

import me.blueslime.meteor.configuration.api.ConfigurationSource;
import me.blueslime.meteor.serialization.api.*;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.*;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;

/** Bounded UTF-8 file source. Use one runtime writer per trusted local path. */
public final class FileConfigurationSource implements ConfigurationSource {
    private final Path path;
    private final DocumentFormat format;
    private final int maxBytes;

    @FunctionalInterface
    public interface ReplacementEncoder {
        String encode(DataValue.ObjectValue document, Optional<String> previous);
    }

    private final ReplacementEncoder replacementEncoder;

    public FileConfigurationSource(Path path, DocumentFormat format, int maxBytes) {
        this(path, format, maxBytes, null);
    }

    /** Opt-in format-preserving replacement encoder. Initial creation never reads an old file. */
    public FileConfigurationSource(
        Path path,
        DocumentFormat format,
        int maxBytes,
        ReplacementEncoder replacementEncoder
    ) {
        this.path = Objects.requireNonNull(path).toAbsolutePath().normalize();
        if (this.path.getFileName() == null) {
            throw new IllegalArgumentException("Expected a file path");
        }
        this.format = Objects.requireNonNull(format);
        if (maxBytes < 1 || maxBytes > 64 * 1024 * 1024) {
            throw new IllegalArgumentException("Invalid byte limit");
        }
        this.maxBytes = maxBytes;
        this.replacementEncoder = replacementEncoder;
    }

    public FileConfigurationSource(Path path, DocumentFormat format) {
        this(path, format, 8 * 1024 * 1024);
    }

    public Path path() {
        return path;
    }

    @Override
    public Optional<DataValue.ObjectValue> read() throws IOException {
        return readText().map(format::decodeObject);
    }

    private Optional<String> readText() throws IOException {
        byte[] bytes;
        try {
            var attributes = Files.readAttributes(
                path,
                BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS
            );
            if (!attributes.isRegularFile()) {
                throw new IOException("Configuration path must be a regular file");
            }
            try (var input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
                bytes = input.readNBytes(maxBytes + 1);
            }
        } catch (NoSuchFileException absent) {
            return Optional.empty();
        }
        if (bytes.length > maxBytes) {
            throw new SerializationException("Configuration byte limit exceeded");
        }
        var text = StandardCharsets.UTF_8
            .newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
            .toString();
        // A UTF-8 BOM is common in older Windows-created Minecraft configurations.
        if (text.startsWith("\uFEFF")) {
            text = text.substring(1);
        }
        return Optional.of(text);
    }

    @Override
    public boolean create(DataValue.ObjectValue document) throws IOException {
        return write(document, true);
    }

    @Override
    public void replace(DataValue.ObjectValue document) throws IOException {
        write(document, false);
    }

    private boolean write(DataValue.ObjectValue document, boolean createOnly) throws IOException {
        Objects.requireNonNull(document);
        var text = !createOnly && replacementEncoder != null
            ? replacementEncoder.encode(document, readText())
            : format.encode(document);
        var bytes = StandardCharsets.UTF_8
            .newEncoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .encode(java.nio.CharBuffer.wrap(text));
        if (bytes.remaining() > maxBytes) {
            throw new SerializationException("Configuration byte limit exceeded");
        }
        if (Files.isSymbolicLink(path)) {
            throw new IOException("Symbolic link configuration path is not supported");
        }
        Path parent = path.getParent();
        Files.createDirectories(parent);
        Path temporary = Files.createTempFile(parent, ".meteor-config-", ".tmp");
        boolean committed = false;
        try {
            try (var channel = FileChannel.open(
                temporary,
                StandardOpenOption.WRITE,
                StandardOpenOption.TRUNCATE_EXISTING
            )) {
                while (bytes.hasRemaining()) {
                    channel.write(bytes);
                }
                channel.force(true);
            }
            if (createOnly) {
                // Hard-link publication is atomic AND no-clobber. ATOMIC_MOVE alone
                // does not promise no-clobber on all providers.
                try {
                    Files.createLink(path, temporary);
                } catch (FileAlreadyExistsException exists) {
                    return false;
                } catch (UnsupportedOperationException unsupported) {
                    throw new IOException(
                        "Atomic create requires hard-link support; create the file manually",
                        unsupported
                    );
                }
            } else {
                // Fail closed if this file system cannot atomically replace a file.
                Files.move(
                    temporary,
                    path,
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING
                );
            }
            committed = true;
            return true;
        } finally {
            try {
                Files.deleteIfExists(temporary);
            } catch (IOException cleanup) {
                // Do not report a completed publication as a failed write.
                if (!committed) {
                    throw cleanup;
                }
            }
        }
    }
}
