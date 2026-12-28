package me.blueslime.meteor.compat.v3.storage;

import me.blueslime.meteor.configuration.yaml.YamlFormat;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.serialization.api.*;
import me.blueslime.meteor.serialization.json.JsonFormat;
import me.blueslime.meteor.storage.api.*;
import java.nio.*;
import java.nio.charset.*;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.io.*;
import java.util.function.UnaryOperator;

/**
 * Explicit, bounded storage migration. Reads v3 data into a reviewed detached plan. Insert-only
 * copy, no automatic schema assumptions or changes to the legacy source. Use a dedicated/bak-up
 * target in a maintenance window.
 */
public final class LegacyDataMigration {
    private LegacyDataMigration() {}

    public record Limits(
        int records,
        int bytesPerRecord,
        long totalBytes
    ) {
        public Limits {
            if (records < 1
                || records > 100000
                || bytesPerRecord < 1
                || bytesPerRecord > 4_000_000
                || totalBytes < bytesPerRecord
                || totalBytes > 512L * 1024 * 1024) {
                throw new IllegalArgumentException("Migration limits");
            }
        }

        public static Limits defaults() {
            return new Limits(10000, 2_000_000, 64L * 1024 * 1024);
        }
    }

    public record Input(
        String source,
        String sha256,
        DataValue.ObjectValue data
    ) {
        public Input {
            if (Objects.requireNonNull(source).isBlank()
                || source.length() > 512
                || !Objects.requireNonNull(sha256).matches("[a-f0-9]{64}")) {
                throw new IllegalArgumentException("Migration source/digest");
            }
            Objects.requireNonNull(data);
        }
    }

    /**
     * Strict by default: no automatic coercion, missing ID or field loss. Aliases may be removed
     * only after verifying that _extras is exactly reconstructible from migrated secondary fields.
     * Explicitly discarded keys are recorded in the plan (including optional _extras).
     */
    public record Mapping(
        Map<String, String> rename,
        Map<String, UnaryOperator<DataValue>> transform,
        Set<String> discard,
        boolean verifyDerivedExtras
    ) {
        public Mapping {
            rename = Map.copyOf(rename);
            transform = Map.copyOf(transform);
            discard = Set.copyOf(discard);
            if (discard.contains("_id")
                || rename.containsKey("_id") && !"_id".equals(rename.get("_id"))
                || rename.values().stream().anyMatch(String::isBlank)
                || discard.stream().anyMatch(rename::containsKey)
                || verifyDerivedExtras
                    && (discard.contains("_extras") || rename.containsKey("_extras"))) {
                throw new IllegalArgumentException("Conflicting migration mapping");
            }
        }

        public static Mapping strict() {
            return new Mapping(Map.of(), Map.of(), Set.of(), false);
        }
    }

    public record Entry(
        String source,
        String sourceSha256,
        StorageId id,
        DataValue.ObjectValue data,
        List<String> removed
    ) {
        public Entry {
            Objects.requireNonNull(source);
            Objects.requireNonNull(sourceSha256);
            Objects.requireNonNull(id);
            Objects.requireNonNull(data);
            removed = List.copyOf(removed);
        }
    }

    public record Plan(
        NamespacedKey collection,
        int schemaVersion,
        List<Entry> entries
    ) {
        public Plan {
            Objects.requireNonNull(collection);
            if (schemaVersion < 1) {
                throw new IllegalArgumentException("Schema version");
            }
            entries = List.copyOf(entries);
            var ids = new HashSet<StorageId>();
            for (var entry : entries) {
                if (!ids.add(entry.id())) {
                    throw new IllegalArgumentException("Duplicate planned identifier");
                }
            }
        }
    }

    public record Inserted(
        StorageId id,
        long revision,
        DataValue.ObjectValue data
    ) {
        public Inserted {
            Objects.requireNonNull(id);
            Objects.requireNonNull(data);
            if (revision < 1) {
                throw new IllegalArgumentException("Revision");
            }
        }
    }

    public record Receipt(
        NamespacedKey collection,
        int schemaVersion,
        List<Inserted> inserted,
        Optional<String> failure
    ) {
        public Receipt {
            Objects.requireNonNull(collection);
            if (schemaVersion < 1) {
                throw new IllegalArgumentException("Schema version");
            }
            inserted = List.copyOf(inserted);
            Objects.requireNonNull(failure);
        }

        public boolean complete() {
            return failure.isEmpty();
        }
    }

    public record Rollback(
        List<StorageId> removed,
        List<StorageId> retained
    ) {
        public Rollback {
            removed = List.copyOf(removed);
            retained = List.copyOf(retained);
        }
    }

    /**
     * Read precisely one legacy class folder (v3 simple class name, containing one YAML document
     * per entity).
     */
    public static List<Input> readYamlDirectory(Path classDirectory, Limits limits)
        throws IOException {
        Objects.requireNonNull(limits);
        if (Files.isSymbolicLink(classDirectory)
            || !Files.isDirectory(classDirectory, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Expected real legacy class directory");
        }
        var root = classDirectory.toRealPath();
        List<Path> files;
        try (var paths = Files.list(root)) {
            files = paths.filter(p -> p.getFileName().toString().matches("(?i).+\\.ya?ml"))
                .limit((long) limits.records() + 1)
                .sorted()
                .toList();
        }
        if (files.size() > limits.records()) {
            throw new IOException("Legacy record count limit");
        }
        var result = new ArrayList<Input>();
        long total = 0;
        for (var file : files) {
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
                || Files.isSymbolicLink(file)) {
                throw new IOException(
                    "Legacy record must be regular and not a symlink: " + file.getFileName()
                );
            }
            byte[] bytes;
            try (var in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
                bytes = in.readNBytes(limits.bytesPerRecord() + 1);
            }
            total += bytes.length;
            if (bytes.length > limits.bytesPerRecord() || total > limits.totalBytes()) {
                throw new IOException("Legacy input size limit");
            }
            result.add(
                new Input(
                    file.getFileName().toString(),
                    sha256(bytes),
                    object(new YamlFormat().decode(utf8(bytes)))
                )
            );
        }
        return List.copyOf(result);
    }

    /** Exported JSON document (one row), not a connection to a v3 SQL/Mongo/Redis server. */
    public static Input readJson(String source, byte[] utf8, Limits limits) throws IOException {
        if (utf8.length > limits.bytesPerRecord()) {
            throw new IOException("Legacy input size limit");
        }
        return new Input(source, sha256(utf8), object(new JsonFormat().decode(utf8(utf8))));
    }

    /**
     * SQL v3 stores _id separately from json_data. Verify the row key before accepting payload.
     * Missing payload _id is filled from the authoritative row key. Mismatches are not guessed.
     */
    public static Input readSqlRow(String rowId, byte[] jsonData, Limits limits)
        throws IOException {
        var input = readJson("sql:" + rowId, jsonData, limits);
        var authoritative = DataValue.string(rowId);
        if (input.data().get("_id").filter(value -> !value.equals(authoritative)).isPresent()) {
            throw new IOException(
                "Legacy SQL row and payload IDs differ; explicit export reconciliation required"
            );
        }
        return new Input(input.source(), input.sha256(), input.data().with("_id", authoritative));
    }

    private static String utf8(byte[] bytes) throws IOException {
        return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static DataValue.ObjectValue object(DataValue data) {
        if (!(data instanceof DataValue.ObjectValue doc)) {
            throw new IllegalArgumentException("Legacy entity must be a document");
        }
        return doc;
    }

    public static Plan plan(
        List<Input> records,
        StorageSchema schema,
        Mapping mapping,
        Limits limits
    ) {
        records = List.copyOf(records);
        if (records.size() > limits.records()) {
            throw new IllegalArgumentException("Legacy record count limit");
        }
        var entries = new ArrayList<Entry>();
        var ids = new HashSet<StorageId>();
        long aggregate = 0;
        for (var record : records) {
            SerializationLimits.DEFAULT.validate(record.data());
            aggregate += new JsonFormat().encode(record.data()).getBytes(StandardCharsets.UTF_8).length;
            if (aggregate > limits.totalBytes()) {
                throw new IllegalArgumentException("Legacy plan size limit");
            }
            var data = new LinkedHashMap<String, DataValue>();
            var removed = new ArrayList<String>();
            for (var field : record.data().values().entrySet()) {
                String key = field.getKey();
                if (mapping.discard().contains(key)
                    || mapping.verifyDerivedExtras() && key.equals("_extras")) {
                    removed.add(key);
                    continue;
                }
                String target = mapping.rename().getOrDefault(key, key);
                var transform = mapping.transform().get(target);
                DataValue value = transform == null
                    ? field.getValue()
                    : Objects.requireNonNull(transform.apply(field.getValue()));
                if (data.putIfAbsent(target, value) != null) {
                    throw new IllegalArgumentException("Legacy mapping collision: " + target);
                }
            }
            var output = DataValue.object(data);
            StorageId id = schema.validate(output);
            if (mapping.verifyDerivedExtras() && record.data().get("_extras").isPresent()) {
                verifyExtras(record.data().get("_extras").orElseThrow(), schema, output);
            }
            if (!ids.add(id)) {
                throw new IllegalArgumentException("Duplicate migrated identifier: " + id);
            }
            entries.add(new Entry(record.source(), record.sha256(), id, output, removed));
        }
        return new Plan(schema.collection(), schema.version(), entries);
    }

    private static void verifyExtras(
        DataValue raw,
        StorageSchema schema,
        DataValue.ObjectValue output
    ) {
        if (!(raw instanceof DataValue.ArrayValue array)) {
            throw new IllegalArgumentException("Legacy _extras must be an array");
        }
        var old = new HashSet<String>();
        for (var value : array.values()) {
            if (!(value instanceof DataValue.StringValue text) || !old.add(text.value())) {
                throw new IllegalArgumentException("Legacy _extras must contain unique strings");
            }
        }
        var derived = new HashSet<String>();
        for (var field : schema.fields().values()) {
            if (field.secondaryIdentifier()) {
                output.get(field.key())
                    .ifPresent(
                        value -> {
                            if (value instanceof DataValue.StringValue s) {
                                derived.add(s.value());
                            } else if (value instanceof DataValue.NumberValue n) {
                                derived.add(n.literal());
                            } else if (value instanceof DataValue.BooleanValue b) {
                                derived.add(Boolean.toString(b.value()));
                            } else if (value != DataValue.nil()) {
                                throw new IllegalArgumentException(
                                    "Cannot prove equivalence of non-scalar legacy secondary identifier"
                                );
                            }
                        }
                    );
            }
        }
        if (!old.equals(derived)) {
            throw new IllegalArgumentException(
                "Legacy _extras differs from target secondary identifiers; preserve or explicitly review loss"
            );
        }
    }

    private static void schema(NamespacedKey collection, int version, DocumentStore target) {
        if (!target.schema().collection().equals(collection)
            || target.schema().version() != version) {
            throw new IllegalArgumentException("Migration target schema identity mismatch");
        }
    }

    /**
     * No preflight collisions are written. Races are protected by atomic insert. Partial receipt is
     * always returned for RuntimeException.
     */
    public static Receipt insert(Plan plan, DocumentStore target) {
        schema(plan.collection(), plan.schemaVersion(), target);
        var inserted = new ArrayList<Inserted>();
        try {
            for (var e : plan.entries()) {
                if (!target.schema().validate(e.data()).equals(e.id())) {
                    throw new IllegalArgumentException("Plan ID mismatch");
                }
                if (target.find(e.id()).isPresent()) {
                    return new Receipt(
                        plan.collection(),
                        plan.schemaVersion(),
                        inserted,
                        Optional.of("Target already contains a planned identifier")
                    );
                }
            }
            for (var e : plan.entries()) {
                var result = target.insert(e.data());
                if (!result.applied()) {
                    return new Receipt(
                        plan.collection(),
                        plan.schemaVersion(),
                        inserted,
                        Optional.of("Target insert conflict: " + result.status())
                    );
                }
                var current = result.current().orElseThrow();
                inserted.add(new Inserted(current.id(), current.revision(), current.data()));
                if (!current.id().equals(e.id()) || !current.data().equals(e.data())) {
                    return new Receipt(
                        plan.collection(),
                        plan.schemaVersion(),
                        inserted,
                        Optional.of("Target insert returned different document")
                    );
                }
            }
            return new Receipt(plan.collection(), plan.schemaVersion(), inserted, Optional.empty());
        } catch (RuntimeException e) {
            return new Receipt(
                plan.collection(),
                plan.schemaVersion(),
                inserted,
                Optional.of("Migration stopped: " + e.getClass().getSimpleName())
            );
        }
    }

    /**
     * Conditional cleanup only of unchanged rows from this receipt. Retains
     * changed/missing/conflicted rows for review.
     */
    public static Rollback rollback(Receipt receipt, DocumentStore target) {
        schema(receipt.collection(), receipt.schemaVersion(), target);
        var removed = new ArrayList<StorageId>();
        var retained = new ArrayList<StorageId>();
        for (var row : receipt.inserted().reversed()) {
            try {
                if (target.find(row.id())
                    .filter(d -> d.revision() == row.revision() && d.data().equals(row.data()))
                    .isEmpty()) {
                    retained.add(row.id());
                    continue;
                }
                if (target.delete(row.id(), OptionalLong.of(row.revision())).applied()) {
                    removed.add(row.id());
                } else {
                    retained.add(row.id());
                }
            } catch (RuntimeException e) {
                retained.add(row.id());
            }
        }
        return new Rollback(removed, retained);
    }
}
