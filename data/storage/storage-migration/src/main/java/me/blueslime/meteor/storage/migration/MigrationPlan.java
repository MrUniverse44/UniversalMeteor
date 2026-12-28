package me.blueslime.meteor.storage.migration;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.serialization.api.*;
import me.blueslime.meteor.storage.api.*;
import java.util.*;
import java.util.function.UnaryOperator;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.nio.ByteBuffer;

/**
 * Materializes and validates all records before any writes. No guessed schema or alias conversions.
 */
public final class MigrationPlan {
    /**
     * A discard must include a non-blank reason. Transforms receive the raw value (including
     * EJSON).
     */
    public record Mapping(
        Map<String, String> rename,
        Map<String, UnaryOperator<DataValue>> transform,
        Map<String, String> discard,
        boolean permitNewAliases
    ) {
        public Mapping {
            rename = Map.copyOf(rename);
            transform = Map.copyOf(transform);
            discard = Map.copyOf(discard);
            if (discard.containsKey("_id")
                || rename.containsKey("_id")
                || discard.keySet().stream().anyMatch(rename::containsKey)
                || discard.values().stream().anyMatch(String::isBlank)
                || rename.values().stream().anyMatch(String::isBlank)) {
                throw new IllegalArgumentException("Conflicting/incomplete mapping");
            }
        }

        public static Mapping strict() {
            return new Mapping(Map.of(), Map.of(), Map.of(), false);
        }
    }

    public record Entry(
        String source,
        String sourceSha256,
        StorageId id,
        DataValue.ObjectValue data,
        Map<String, String> discarded
    ) {
        public Entry {
            discarded = Map.copyOf(discarded);
        }
    }

    private final NamespacedKey collection;
    private final int version;
    private final List<Entry> entries;
    private final String fingerprint;
    private final long outputBytes;

    private MigrationPlan(
        StorageSchema schema,
        List<Entry> rows,
        String fingerprint,
        long outputBytes
    ) {
        this.collection = schema.collection();
        this.version = schema.version();
        this.entries = List.copyOf(rows);
        this.fingerprint = fingerprint;
        this.outputBytes = outputBytes;
    }

    public NamespacedKey collection() {
        return collection;
    }

    public int schemaVersion() {
        return version;
    }

    public List<Entry> entries() {
        return entries;
    }

    public String fingerprint() {
        return fingerprint;
    }

    public long outputBytes() {
        return outputBytes;
    }

    public static MigrationPlan build(
        LegacySnapshot snapshot,
        StorageSchema schema,
        Mapping mapping,
        MigrationLimits limits
    ) {
        Objects.requireNonNull(snapshot);
        Objects.requireNonNull(schema);
        Objects.requireNonNull(mapping);
        Objects.requireNonNull(limits);
        if (snapshot.rows().size() > limits.records()
            || snapshot.aliases().size() > limits.aliases()
            || snapshot.bytes() > limits.totalBytes()) {
            throw new IllegalArgumentException("Snapshot exceeds plan limits");
        }
        var rows = new ArrayList<Entry>();
        var targetAliases = new TreeMap<String, String>();
        var sourceAliases = new HashMap<String, Set<String>>();
        snapshot.aliases()
            .forEach(
                (alias, id) -> sourceAliases
                    .computeIfAbsent(id, key -> new HashSet<>())
                    .add(alias)
            );
        var ids = new HashSet<StorageId>();
        long size = 0;
        MessageDigest hash;
        try {
            hash = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
        update(hash, LegacyValues.utf8(schema.collection().toString()));
        update(hash, LegacyValues.utf8(Integer.toString(schema.version())));
        for (var source : snapshot.rows()) {
            var fields = new LinkedHashMap<String, DataValue>();
            var dropped = new TreeMap<String, String>();
            for (var field : source.data().values().entrySet()) {
                String old = field.getKey();
                if (mapping.discard().containsKey(old)) {
                    dropped.put(old, mapping.discard().get(old));
                    continue;
                }
                // YAML's _extras was read into external naming records independently, not an entity
                // field.
                if (old.equals("_extras")
                    && !mapping.rename().containsKey(old)
                    && !schema.fields().containsKey(old)) {
                    verifyEmbeddedAliases(
                        field.getValue(),
                        sourceAliases.getOrDefault(source.physicalId(), Set.of())
                    );
                    dropped.put(old, "Verified against physical legacy naming inventory");
                    continue;
                }
                String next = mapping.rename().getOrDefault(old, old);
                var conversion = mapping.transform().get(next);
                DataValue value = conversion == null
                    ? LegacyValues.normalize(field.getValue())
                    : Objects.requireNonNull(
                        conversion.apply(field.getValue()),
                        "Null transform result"
                    );
                if (fields.putIfAbsent(next, value) != null) {
                    throw new IllegalArgumentException("Mapping key collision: " + next);
                }
            }
            var doc = DataValue.object(fields);
            var id = schema.validate(doc);
            if (!ids.add(id)) {
                throw new IllegalArgumentException("Duplicate mapped identifier: " + id);
            }
            // EXACT uniqueness is not a case-insensitive v3 naming lookup. ALIAS supports scalar or
            // string lists.
            for (var field : schema.fields().values()) {
                if (field.secondaryIdentifier() && field.uniquePolicy() != UniquePolicy.EXACT) {
                    var value = doc.get(field.key()).or(() -> field.defaultValue());
                    if (value.isEmpty() || value.get() == DataValue.nil()) {
                        continue;
                    }
                    List<DataValue> naming = value.get() instanceof DataValue.ArrayValue array
                        && field.uniquePolicy() == UniquePolicy.ALIAS
                            ? array.values()
                            : List.of(value.get());
                    for (var item : naming) {
                        if (field.uniquePolicy() == UniquePolicy.ALIAS
                            && !(item instanceof DataValue.StringValue)) {
                            throw new IllegalArgumentException("Unique alias must contain strings");
                        }
                        String alias = LegacyValues.normalizedAlias(LegacyValues.scalarText(item));
                        String prior = targetAliases.putIfAbsent(alias, source.physicalId());
                        if (prior != null && !prior.equals(source.physicalId())) {
                            throw new IllegalArgumentException("Ambiguous target alias: " + alias);
                        }
                    }
                }
            }
            byte[] encoded = LegacyValues.canonical(doc);
            size += encoded.length;
            if (encoded.length > limits.recordBytes() || size > limits.totalBytes()) {
                throw new IllegalArgumentException("Transformed output exceeds migration limit");
            }
            update(hash, LegacyValues.utf8(source.physicalId()));
            update(hash, LegacyValues.utf8(source.source()));
            update(hash, LegacyValues.utf8(source.sha256()));
            update(hash, encoded);
            dropped.forEach(
                (k, v) -> {
                    update(hash, LegacyValues.utf8(k));
                    update(hash, LegacyValues.utf8(v));
                }
            );
            rows.add(new Entry(source.source(), source.sha256(), id, doc, dropped));
        }
        for (var alias : snapshot.aliases().entrySet()) {
            if (!alias.getValue().equals(targetAliases.get(alias.getKey()))) {
                throw new IllegalArgumentException(
                    "Legacy alias missing or remapped: " + alias.getKey()
                );
            }
        }
        if (!mapping.permitNewAliases() && !snapshot.aliases().equals(targetAliases)) {
            throw new IllegalArgumentException(
                "Target naming differs; review additional aliases explicitly"
            );
        }
        new TreeMap<>(snapshot.aliases())
            .forEach(
                (k, v) -> {
                    update(hash, LegacyValues.utf8(k));
                    update(hash, LegacyValues.utf8(v));
                }
            );
        return new MigrationPlan(schema, rows, HexFormat.of().formatHex(hash.digest()), size);
    }

    private static void verifyEmbeddedAliases(DataValue value, Set<String> aliases) {
        if (!(value instanceof DataValue.ArrayValue array)) {
            throw new IllegalArgumentException("Legacy _extras must be an array");
        }
        var embedded = new HashSet<String>();
        for (var child : array.values()) {
            if (!(child instanceof DataValue.StringValue text)) {
                throw new IllegalArgumentException("Legacy _extras must contain strings");
            }
            String alias = LegacyValues.normalizedAlias(text.value());
            if (!embedded.add(alias) || !aliases.contains(alias)) {
                throw new IllegalArgumentException("Unverified embedded legacy alias: " + alias);
            }
        }
        if (embedded.size() != aliases.size()) {
            throw new IllegalArgumentException("Embedded and physical naming inventories disagree");
        }
    }

    private static void update(MessageDigest hash, byte[] value) {
        hash.update(ByteBuffer.allocate(4).putInt(value.length).array());
        hash.update(value);
    }
}
