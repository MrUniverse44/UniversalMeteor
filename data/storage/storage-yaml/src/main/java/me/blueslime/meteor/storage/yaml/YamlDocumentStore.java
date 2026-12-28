package me.blueslime.meteor.storage.yaml;

import me.blueslime.meteor.configuration.runtime.FileConfigurationSource;
import me.blueslime.meteor.configuration.yaml.YamlFiles;
import me.blueslime.meteor.serialization.api.*;
import me.blueslime.meteor.storage.api.*;
import me.blueslime.meteor.storage.runtime.*;
import java.io.IOException;
import java.nio.channels.*;
import java.nio.file.*;
import java.util.*;

/**
 * Single-cooperating-writer local YAML engine. Exact collection/version envelope, per-collection
 * filesystem lease and atomic whole-document replacement.
 */
public final class YamlDocumentStore extends TransactionalDocumentStore {
    private final FileConfigurationSource source;
    private final FileChannel channel;
    private final FileLock lease;
    private DataValue.ObjectValue committed;

    private YamlDocumentStore(
        StorageSchema schema,
        StorageLimits limits,
        FileConfigurationSource source,
        FileChannel channel,
        FileLock lease,
        DataValue.ObjectValue committed,
        Initial initial
    ) {
        super(schema, limits, initial.documents(), initial.revision());
        this.source = source;
        this.channel = channel;
        this.lease = lease;
        this.committed = committed;
    }

    public static YamlDocumentStore open(Path root, StorageSchema schema) {
        return open(
            root,
            schema,
            StorageLimits.defaults(),
            SerializationLimits.DEFAULT,
            8 * 1024 * 1024
        );
    }

    public static YamlDocumentStore open(
        Path root,
        StorageSchema schema,
        StorageLimits limits,
        SerializationLimits fileLimits,
        int maxBytes
    ) {
        FileChannel channel = null;
        FileLock lease = null;
        try {
            var dir = Files.createDirectories(root.toAbsolutePath()).toRealPath();
            var ns = dir.resolve(schema.collection().namespace());
            ensureDir(ns);
            dir = ns;
            var parts = schema.collection().path().split("/");
            for (int i = 0; i < parts.length - 1; i++) {
                dir = dir.resolve(parts[i]);
                ensureDir(dir);
            }
            var file = dir.resolve(parts[parts.length - 1] + ".yml");
            var marker = dir.resolve(parts[parts.length - 1] + ".lock");
            if (Files.isSymbolicLink(file) || Files.isSymbolicLink(marker)) {
                throw new IOException("Symbolic link store path");
            }
            channel = FileChannel.open(
                marker,
                StandardOpenOption.CREATE,
                StandardOpenOption.WRITE,
                LinkOption.NOFOLLOW_LINKS
            );
            try {
                lease = channel.tryLock();
            } catch (OverlappingFileLockException ex) {
                throw new StorageException(
                    StorageException.Code.OWNERSHIP,
                    "Collection already open",
                    ex
                );
            }
            if (lease == null) {
                throw new StorageException(
                    StorageException.Code.OWNERSHIP,
                    "Collection already open"
                );
            }
            var source = YamlFiles.source(file, fileLimits, maxBytes);
            var read = source.read();
            DataValue.ObjectValue stored;
            if (read.isEmpty()) {
                stored = envelope(schema, Map.of(), 0);
                if (!source.create(stored)) {
                    stored = source.read()
                        .orElseThrow(() -> new IOException("Collection disappeared"));
                }
            } else {
                stored = read.orElseThrow();
            }
            var initial = parse(schema, stored);
            return new YamlDocumentStore(schema, limits, source, channel, lease, stored, initial);
        } catch (IOException | RuntimeException failure) {
            try {
                if (lease != null) {
                    lease.release();
                }
            } catch (IOException cleanup) {
                failure.addSuppressed(cleanup);
            }
            try {
                if (channel != null) {
                    channel.close();
                }
            } catch (IOException cleanup) {
                failure.addSuppressed(cleanup);
            }
            if (failure instanceof StorageException se) {
                throw se;
            }
            if (failure instanceof SerializationException) {
                throw new StorageException(
                    StorageException.Code.CORRUPT_DATA,
                    "Invalid YAML collection",
                    failure
                );
            }
            throw new StorageException(
                StorageException.Code.IO,
                "Cannot open YAML collection",
                failure
            );
        }
    }

    private static void ensureDir(Path path) throws IOException {
        if (Files.isSymbolicLink(path)) {
            throw new IOException("Symbolic link collection directory");
        }
        Files.createDirectories(path);
    }

    public Path file() {
        return source.path();
    }

    private static DataValue.ObjectValue envelope(
        StorageSchema schema,
        Map<StorageId, StorageDocument> docs,
        long revision
    ) {
        var entries = docs.values().stream()
            .sorted(Comparator.comparing(StorageDocument::id))
            .map(
                d -> (DataValue) DataValue.object(
                    Map.of(
                        "revision",
                        DataValue.number(d.revision()),
                        "data",
                        d.data()
                    )
                )
            )
            .toList();
        return DataValue.object(
            Map.of(
                "collection",
                DataValue.string(schema.collection().toString()),
                "schema-version",
                DataValue.number(schema.version()),
                "revision-clock",
                DataValue.number(revision),
                "documents",
                DataValue.array(entries)
            )
        );
    }

    private record Initial(
        List<StorageDocument> documents,
        long revision
    ) {}

    private static Initial parse(StorageSchema schema, DataValue.ObjectValue envelope) {
        try {
            if (!envelope.values()
                .keySet()
                .equals(
                    Set.of(
                        "collection",
                        "schema-version",
                        "revision-clock",
                        "documents"
                    )
                )
                || !Codecs.STRING
                    .decode(envelope.get("collection").orElseThrow())
                    .equals(schema.collection().toString())
                || Codecs.INT.decode(envelope.get("schema-version").orElseThrow()) != schema.version()) {
                throw new StorageException(
                    StorageException.Code.CORRUPT_DATA,
                    "Collection/schema version mismatch; explicit migration required"
                );
            }
            if (!(envelope.get("documents").orElseThrow() instanceof DataValue.ArrayValue array)) {
                throw new IllegalArgumentException("Expected documents list");
            }
            var result = new ArrayList<StorageDocument>();
            for (var value : array.values()) {
                if (!(value instanceof DataValue.ObjectValue entry)
                    || !entry.values().keySet().equals(Set.of("revision", "data"))) {
                    throw new IllegalArgumentException("Invalid document envelope");
                }
                var doc = Codecs.OBJECT.decode(entry.get("data").orElseThrow());
                var id = schema.validate(doc);
                result.add(
                    new StorageDocument(
                        id,
                        Codecs.LONG.decode(entry.get("revision").orElseThrow()),
                        doc
                    )
                );
            }
            return new Initial(
                List.copyOf(result),
                Codecs.LONG.decode(envelope.get("revision-clock").orElseThrow())
            );
        } catch (RuntimeException ex) {
            if (ex instanceof StorageException se
                && se.code() == StorageException.Code.CORRUPT_DATA) {
                throw se;
            }
            throw new StorageException(
                StorageException.Code.CORRUPT_DATA,
                "Invalid stored document",
                ex
            );
        }
    }

    @Override
    protected void persist(Map<StorageId, StorageDocument> candidate, long revision) {
        var next = envelope(schema(), candidate, revision);
        try {
            var current = source.read();
            if (current.isEmpty() || !current.orElseThrow().equals(committed)) {
                throw new StorageException(
                    StorageException.Code.OWNERSHIP,
                    "YAML changed outside the owned collection; reopen explicitly"
                );
            }
            source.replace(next);
            committed = next;
        } catch (IOException | SerializationException e) {
            throw new StorageException(
                StorageException.Code.IO,
                "YAML atomic replacement failed",
                e
            );
        }
    }

    @Override
    protected void release() {
        try {
            if (lease.isValid()) {
                lease.release();
            }
            channel.close();
        } catch (IOException ex) {
            throw new StorageException(
                StorageException.Code.IO,
                "YAML collection lease release failed",
                ex
            );
        }
    }
}
