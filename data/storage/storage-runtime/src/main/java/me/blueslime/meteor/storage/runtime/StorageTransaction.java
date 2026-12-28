package me.blueslime.meteor.storage.runtime;

import me.blueslime.meteor.storage.api.*;
import me.blueslime.meteor.storage.codec.StorageCodec;
import java.util.*;

/**
 * Synchronous typed operations on the supplied single-collection application transaction. Retaining
 * the view or crossing threads is rejected by the engine.
 */
public final class StorageTransaction<T, I> {
    private final StorageCodec<T, I> codec;
    private final DocumentStore view;

    StorageTransaction(StorageCodec<T, I> codec, DocumentStore view) {
        this.codec = codec;
        this.view = view;
    }

    private StoredEntity<T> map(StorageDocument d) {
        return new StoredEntity<>(d.id(), d.revision(), codec.decode(d.data()));
    }

    public Optional<StoredEntity<T>> find(I id) {
        return view.find(codec.id(id)).map(this::map);
    }

    public StorageResult<StoredEntity<T>> insert(T value) {
        return view.insert(codec.encode(value)).map(this::map);
    }

    public StorageResult<StoredEntity<T>> upsert(T value) {
        return view.upsert(codec.encode(value)).map(this::map);
    }

    public StorageResult<StoredEntity<T>> replace(T value, long revision) {
        return view.replace(codec.encode(value), OptionalLong.of(revision)).map(this::map);
    }

    public StorageResult<StoredEntity<T>> mutate(I id, StorageMutation mutation) {
        return view.mutate(codec.id(id), mutation).map(this::map);
    }

    public StorageResult<StoredEntity<T>> delete(I id, long revision) {
        return view.delete(codec.id(id), OptionalLong.of(revision)).map(this::map);
    }

    public long count(StoragePredicate predicate, QueryMode mode) {
        return view.count(predicate, mode);
    }

    public StoragePage<StoredEntity<T>> query(StorageQuery query) {
        var result = view.query(query);
        return new StoragePage<>(
            result.items().stream().map(this::map).toList(),
            result.nextOffset(),
            result.nextCursor()
        );
    }
}
