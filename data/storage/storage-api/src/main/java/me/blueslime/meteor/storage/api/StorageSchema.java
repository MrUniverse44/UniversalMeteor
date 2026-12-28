package me.blueslime.meteor.storage.api;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.serialization.api.DataValue;
import java.util.*;

/**
 * Versioned stable collection contract. Unknown fields fail closed to avoid silent legacy-data
 * loss.
 */
public final class StorageSchema {
    private final NamespacedKey collection;
    private final int version;
    private final StorageField<?> id;
    private final Map<String, StorageField<?>> fields;

    public StorageSchema(
        NamespacedKey collection,
        int version,
        StorageField<?> id,
        List<StorageField<?>> values
    ) {
        this.collection = Objects.requireNonNull(collection);
        if (version < 1) {
            throw new IllegalArgumentException("Schema version");
        }
        this.version = version;
        this.id = Objects.requireNonNull(id);
        if (!id.identifier()) {
            throw new IllegalArgumentException("Primary identifier required");
        }
        var copy = new LinkedHashMap<String, StorageField<?>>();
        copy.put(id.key(), id);
        for (var f : List.copyOf(values)) {
            if (copy.putIfAbsent(f.key(), f) != null || f.identifier()) {
                throw new IllegalArgumentException("Duplicate storage field: " + f.key());
            }
        }
        fields = Collections.unmodifiableMap(copy);
    }

    public NamespacedKey collection() {
        return collection;
    }

    public int version() {
        return version;
    }

    public StorageField<?> identifier() {
        return id;
    }

    /**
     * Explicit/native bounded scalar indexes. Each field declares its own projection eligibility.
     */
    public List<StorageField<?>> indexes() {
        return fields.values().stream().filter(StorageField::queryIndexed).toList();
    }

    public Map<String, StorageField<?>> fields() {
        return fields;
    }

    public StorageField<?> field(String name) {
        var f = fields.get(name);
        if (f == null) {
            throw new StorageException(
                StorageException.Code.VALIDATION,
                "Unknown storage field: " + name
            );
        }
        return f;
    }

    /**
     * Checks shape/required keys/identity only, without constructing values through codecs. For
     * untrusted documents use validate(). Typed codec writers already encode each field.
     */
    public StorageId validateStructure(DataValue.ObjectValue doc) {
        Objects.requireNonNull(doc);
        for (String key : doc.values().keySet()) {
            field(key);
        }
        for (var f : fields.values()) {
            if (!doc.values().containsKey(f.key())
                && f.defaultValue().isEmpty()
                && (f.required() || !f.nullable())) {
                throw new StorageException(
                    StorageException.Code.VALIDATION,
                    "Missing required/non-null field " + f.key()
                );
            }
        }
        return new StorageId(doc.get("_id").orElseThrow());
    }

    public StorageId validate(DataValue.ObjectValue doc) {
        StorageId id = validateStructure(doc);
        for (var entry : doc.values().entrySet()) {
            field(entry.getKey()).decode(entry.getValue());
        }
        return id;
    }
}
