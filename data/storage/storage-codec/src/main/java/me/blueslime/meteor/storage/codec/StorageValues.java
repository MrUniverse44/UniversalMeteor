package me.blueslime.meteor.storage.codec;

import me.blueslime.meteor.serialization.api.DataValue;
import me.blueslime.meteor.storage.api.*;
import java.util.*;

/** Validated constructor inputs. Each member is decoded exactly once (including nested models). */
public final class StorageValues {
    private final StorageSchema schema;
    private final DataValue.ObjectValue document;
    private final Map<String, Object> decoded;

    public StorageValues(StorageSchema schema, DataValue.ObjectValue document) {
        this.schema = Objects.requireNonNull(schema);
        this.document = Objects.requireNonNull(document);
        schema.validateStructure(document);
        var values = new HashMap<String, Object>();
        for (var field : schema.fields().values()) {
            values.put(field.key(), field.read(document));
        }
        decoded = Collections.unmodifiableMap(values);
    }

    public StorageSchema schema() {
        return schema;
    }

    public DataValue.ObjectValue document() {
        return document;
    }

    @SuppressWarnings("unchecked")
    public <T> T get(StorageField<T> field) {
        if (schema.field(field.key()) != field) {
            throw new IllegalArgumentException("Field does not belong to schema");
        }
        return (T) decoded.get(field.key());
    }
}
