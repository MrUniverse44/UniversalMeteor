package me.blueslime.meteor.storage.api;

import java.util.*;

/** Deterministic bounded paging with ID tie-breaker. Offset pages are not multi-call snapshots. */
public record StorageQuery(
    StoragePredicate filter,
    List<Order> order,
    int limit,
    int offset,
    QueryMode mode
) {
    public enum Direction {
        ASC,
        DESC
    }

    public record Order(
        String key,
        Direction direction
    ) {
        public Order {
            Objects.requireNonNull(key);
            Objects.requireNonNull(direction);
        }
    }

    public StorageQuery(StoragePredicate filter, List<Order> order, int limit, int offset) {
        this(filter, order, limit, offset, QueryMode.ALLOW_BOUNDED_SCAN);
    }

    public StorageQuery {
        Objects.requireNonNull(filter);
        Objects.requireNonNull(mode);
        order = List.copyOf(order);
        if (limit < 1 || offset < 0) {
            throw new IllegalArgumentException("Invalid page");
        }
    }

    /**
     * Creates a query using the specified filter and default ordering and pagination.
     *
     * <p>Example: {@code StorageQuery.where(StoragePredicate.all()).page(20, 0)}.
     */
    public static StorageQuery where(StoragePredicate value) {
        return new StorageQuery(value, List.of(), 100, 0);
    }

    public static StorageQuery all() {
        return where(StoragePredicate.all());
    }

    /**
     * Returns a query with an additional sort field in the specified direction.
     */
    public StorageQuery orderBy(StorageField<?> field, Direction direction) {
        var copy = new ArrayList<>(order);
        copy.add(new Order(field.key(), direction));
        return new StorageQuery(filter, copy, limit, offset, mode);
    }

    /**
     * Returns a query with the specified result limit and offset.
     */
    public StorageQuery page(int limit, int offset) {
        return new StorageQuery(filter, order, limit, offset, mode);
    }

    /**
     * Keyset continuation for a single-type primary ID and ascending ID order. Custom order
     * requires a compound cursor, not this shortcut.
     */
    public <T> StorageQuery afterId(StorageField<T> id, T last) {
        if (!id.identifier()
            || order.stream()
                .anyMatch(o -> !o.key().equals("_id") || o.direction() != Direction.ASC)) {
            throw new IllegalArgumentException(
                "ID keyset requires ascending primary identity order"
            );
        }
        return new StorageQuery(StoragePredicate.and(filter, id.gt(last)), order, limit, 0, mode);
    }

    /**
     * Seek the next compound page. Replace the previous direct continuation rather than growing
     * predicates.
     */
    public StorageQuery after(StorageCursor cursor) {
        Objects.requireNonNull(cursor);
        if (!StorageCursor.effectiveOrder(order).equals(cursor.order())) {
            throw new IllegalArgumentException("Cursor order mismatch");
        }
        StoragePredicate base = filter;
        if (base instanceof StoragePredicate.After) {
            base = StoragePredicate.all();
        } else if (base instanceof StoragePredicate.And and) {
            var terms = and.terms().stream()
                .filter(p -> !(p instanceof StoragePredicate.After))
                .toList();
            base = terms.isEmpty()
                ? StoragePredicate.all()
                : terms.size() == 1
                    ? terms.getFirst()
                    : new StoragePredicate.And(terms);
        }
        return new StorageQuery(
            StoragePredicate.and(base, new StoragePredicate.After(cursor)),
            order,
            limit,
            0,
            mode
        );
    }

    public StorageQuery nativeOnly() {
        return new StorageQuery(filter, order, limit, offset, QueryMode.REQUIRE_NATIVE);
    }
}
