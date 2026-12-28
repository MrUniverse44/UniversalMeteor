package me.blueslime.meteor.storage.migration;

import me.blueslime.meteor.serialization.api.*;
import java.util.*;

/**
 * Detached source inventory. An alias is a physical legacy name, not inferred from target schema.
 */
public final class LegacySnapshot {
    public record Row(
        String physicalId,
        String source,
        String sha256,
        DataValue.ObjectValue data
    ) {}

    private final List<Row> rows;
    private final Map<String, String> aliases;
    private final long bytes;

    private LegacySnapshot(List<Row> rows, Map<String, String> aliases, long bytes) {
        this.rows = List.copyOf(rows);
        this.aliases = Map.copyOf(aliases);
        this.bytes = bytes;
    }

    public List<Row> rows() {
        return rows;
    }

    public Map<String, String> aliases() {
        return aliases;
    }

    public long bytes() {
        return bytes;
    }

    /** Use only for a complete collection and its complete naming index, on a quiesced copy. */
    public static Builder builder(MigrationLimits limits) {
        return new Builder(limits);
    }

    public static final class Builder {
        private final MigrationLimits limits;
        private final SortedMap<String, Row> rows = new TreeMap<>();
        private final SortedMap<String, String> aliases = new TreeMap<>();
        private long bytes;

        private Builder(MigrationLimits limits) {
            this.limits = Objects.requireNonNull(limits);
        }

        private void charge(long count) {
            if (count < 0 || count > limits.totalBytes() - bytes) {
                throw new IllegalArgumentException("Legacy migration byte limit");
            }
            bytes += count;
        }

        public Builder addJson(String id, String source, byte[] json, boolean mayFillMissing) {
            return addRow(
                id,
                source,
                LegacyValues.json(json, limits),
                LegacyValues.digest(json),
                json.length,
                mayFillMissing
            );
        }

        public Builder addRow(
            String id,
            String source,
            DataValue.ObjectValue document,
            String digest,
            int sourceBytes,
            boolean mayFillMissing
        ) {
            if (rows.size() >= limits.records()
                || sourceBytes < 0
                || sourceBytes > limits.recordBytes()
                || source == null
                || source.isBlank()
                || source.length() > limits.recordBytes()
                || id == null
                || id.length() > limits.recordBytes()
                || digest == null
                || !digest.matches("[0-9a-f]{64}")) {
                throw new IllegalArgumentException("Invalid/bounded legacy record");
            }
            Objects.requireNonNull(document);
            document = LegacyValues.verifyPhysicalId(id, document, mayFillMissing);
            int decodedBytes = LegacyValues.canonical(document).length;
            if (decodedBytes > limits.recordBytes()) {
                throw new IllegalArgumentException("Decoded legacy record size limit");
            }
            charge(
                Math.max(sourceBytes, decodedBytes)
                    + (long) LegacyValues.utf8(source).length
                    + LegacyValues.utf8(id).length
            );
            if (rows.putIfAbsent(id, new Row(id, source, digest, document)) != null) {
                throw new IllegalArgumentException("Duplicate physical legacy ID: " + id);
            }
            return this;
        }

        /**
         * The actual v3 naming indexes are lowercased (Locale.ENGLISH). Noncanonical keys are
         * corrupt.
         */
        public Builder addAlias(String normalized, String physicalId) {
            if (normalized == null
                || normalized.length() > limits.recordBytes()
                || physicalId == null
                || physicalId.isEmpty()
                || physicalId.length() > limits.recordBytes()
                || !LegacyValues.normalizedAlias(normalized).equals(normalized)) {
                throw new IllegalArgumentException("Malformed legacy naming entry");
            }
            if (aliases.size() >= limits.aliases()) {
                throw new IllegalArgumentException("Legacy alias count limit");
            }
            if (aliases.putIfAbsent(normalized, physicalId) != null) {
                throw new IllegalArgumentException("Duplicate legacy naming entry: " + normalized);
            }
            long namingBytes = (long) LegacyValues.utf8(normalized).length
                + LegacyValues.utf8(physicalId).length;
            if (namingBytes > limits.recordBytes()) {
                throw new IllegalArgumentException("Legacy alias size limit");
            }
            charge(namingBytes);
            return this;
        }

        public LegacySnapshot build() {
            for (var entry : aliases.entrySet()) {
                if (!rows.containsKey(entry.getValue())) {
                    throw new IllegalArgumentException("Orphan legacy alias: " + entry.getKey());
                }
            }
            return new LegacySnapshot(new ArrayList<>(rows.values()), aliases, bytes);
        }
    }
}
