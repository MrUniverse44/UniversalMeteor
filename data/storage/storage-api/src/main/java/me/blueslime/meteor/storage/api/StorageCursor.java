package me.blueslime.meteor.storage.api;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.serialization.api.DataValue;
import java.util.*;

/**
 * Detached continuation for exact compound scalar order, with absent distinct from null. Not a
 * database snapshot or an authorization token.
 */
public record StorageCursor(
    NamespacedKey collection,
    int schemaVersion,
    List<StorageQuery.Order> order,
    List<Optional<DataValue>> position
) {
    public StorageCursor {
        Objects.requireNonNull(collection);
        order = List.copyOf(order);
        position = List.copyOf(position);
        if (schemaVersion < 1
            || order.isEmpty()
            || order.size() > 9
            || order.size() != position.size()
            || !effectiveOrder(order).equals(order)) {
            throw new IllegalArgumentException("Invalid compound cursor");
        }
        for (int i = 0; i < order.size(); i++) {
            var value = position.get(i).orElse(null);
            if (value instanceof DataValue.ObjectValue || value instanceof DataValue.ArrayValue) {
                throw new IllegalArgumentException("Cursor must contain scalar order values");
            }
            if (order.get(i).key().equals("_id")) {
                new StorageId(Objects.requireNonNull(value, "Cursor identity missing"));
            }
        }
    }

    public static List<StorageQuery.Order> effectiveOrder(List<StorageQuery.Order> requested) {
        var keys = new LinkedHashMap<String, StorageQuery.Order>();
        for (var item : requested) {
            keys.putIfAbsent(item.key(), item);
        }
        keys.putIfAbsent("_id", new StorageQuery.Order("_id", StorageQuery.Direction.ASC));
        return List.copyOf(keys.values());
    }

    public static StorageCursor from(
        StorageSchema schema,
        List<StorageQuery.Order> requested,
        StorageDocument last
    ) {
        var order = effectiveOrder(requested);
        var values = new ArrayList<Optional<DataValue>>(order.size());
        for (var item : order) {
            schema.field(item.key());
            values.add(last.data().get(item.key()));
        }
        return new StorageCursor(schema.collection(), schema.version(), order, values);
    }
}
