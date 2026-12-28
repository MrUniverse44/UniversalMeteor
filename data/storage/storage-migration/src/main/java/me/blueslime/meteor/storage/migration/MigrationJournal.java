package me.blueslime.meteor.storage.migration;

import me.blueslime.meteor.serialization.api.DataValue;
import me.blueslime.meteor.storage.api.StorageDocument;
import me.blueslime.meteor.storage.api.StorageId;
import java.io.*;
import java.nio.*;
import java.nio.channels.*;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;

/**
 * Optional fsync'd JSONL audit of intent and acknowledgment for crash reconciliation. Never
 * authorizes reopening/rolling back a different DB. An intent without an acknowledgment is UNKNOWN.
 * inspect the dedicated target against the original plan, do not replay blindly.
 */
public final class MigrationJournal implements AutoCloseable {
    private final FileChannel channel;
    private final String fingerprint;
    private boolean attached;

    private MigrationJournal(FileChannel channel, String fingerprint) {
        this.channel = channel;
        this.fingerprint = fingerprint;
    }

    /**
     * Explicit path, created new (never overwrites an existing file). targetLabel is operator
     * evidence, not a DB identity.
     */
    public static MigrationJournal create(Path path, MigrationPlan plan, String targetLabel)
        throws IOException {
        if (targetLabel == null || targetLabel.isBlank()) {
            throw new IllegalArgumentException("Target label required");
        }
        var file = FileChannel.open(path, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        var journal = new MigrationJournal(file, plan.fingerprint());
        try {
            journal.append(
                "header",
                Map.of(
                    "collection",
                    DataValue.string(plan.collection().toString()),
                    "schema",
                    DataValue.number(plan.schemaVersion()),
                    "plan",
                    DataValue.string(plan.fingerprint()),
                    "targetLabel",
                    DataValue.string(targetLabel),
                    "records",
                    DataValue.number(plan.entries().size())
                )
            );
            return journal;
        } catch (IOException | RuntimeException e) {
            file.close();
            throw e;
        }
    }

    synchronized void attach(MigrationPlan plan) {
        if (attached || !fingerprint.equals(plan.fingerprint())) {
            throw new IllegalArgumentException("Journal already attached or plan differs");
        }
        attached = true;
    }

    void intent(MigrationPlan.Entry entry) throws IOException {
        append(
            "intent",
            Map.of(
                "id",
                entry.id().value(),
                "targetSha256",
                DataValue.string(LegacyValues.digest(LegacyValues.canonical(entry.data()))),
                "sourceSha256",
                DataValue.string(entry.sourceSha256())
            )
        );
    }

    void acknowledged(StorageDocument row) throws IOException {
        append(
            "acknowledged",
            Map.of(
                "id",
                row.id().value(),
                "revision",
                DataValue.number(row.revision()),
                "targetSha256",
                DataValue.string(LegacyValues.digest(LegacyValues.canonical(row.data())))
            )
        );
    }

    void rejected(StorageId id, String status) throws IOException {
        append("rejected", Map.of("id", id.value(), "status", DataValue.string(status)));
    }

    void completed() throws IOException {
        append("completed", Map.of());
    }

    private synchronized void append(String event, Map<String, DataValue> fields)
        throws IOException {
        var values = new LinkedHashMap<>(fields);
        values.put("event", DataValue.string(event));
        values.put("time", DataValue.string(Instant.now().toString()));
        byte[] bytes = LegacyValues.canonical(DataValue.object(values));
        var buffer = ByteBuffer.allocate(bytes.length + 1).put(bytes).put((byte) '\n').flip();
        while (buffer.hasRemaining()) {
            channel.write(buffer);
        }
        channel.force(true);
    }

    @Override
    public void close() throws IOException {
        channel.close();
    }
}
