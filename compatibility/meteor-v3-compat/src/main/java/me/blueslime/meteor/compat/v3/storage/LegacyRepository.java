package me.blueslime.meteor.compat.v3.storage;

import me.blueslime.meteor.core.concurrency.TaskHandle;
import me.blueslime.meteor.storage.api.*;
import me.blueslime.meteor.storage.runtime.StorageRepository;
import me.blueslime.meteor.storage.runtime.StoredEntity;
import java.util.*;
import java.util.concurrent.CompletionStage;
import java.util.function.Function;

/**
 * Source migration helper preserving familiar operation names over a v4 typed, borrowed repository.
 * It does not own or close the underlying scope, start an executor, scan classes, or discard
 * conflicts.
 */
public final class LegacyRepository<T, I> {
    private final StorageRepository<T, I> repository;

    public LegacyRepository(StorageRepository<T, I> repository) {
        this.repository = Objects.requireNonNull(repository);
    }

    public Optional<T> loadByIdSync(I id) {
        return repository.find(id).map(StoredEntity::value);
    }

    public StorageResult<StoredEntity<T>> saveOrUpdateSync(T object) {
        return repository.upsert(object);
    }

    public StorageResult<StoredEntity<T>> deleteByIdSync(I id, long revision) {
        return repository.delete(id, revision);
    }

    public StoragePage<T> matchSync(StorageQuery query) {
        return values(repository.query(query));
    }

    public long countSync(StoragePredicate predicate) {
        return repository.count(predicate);
    }

    public long countSync() {
        return countSync(StoragePredicate.all());
    }

    public CompletionStage<Optional<T>> loadByIdAsync(I id) {
        return adapt(repository.findAsync(id), result -> result.map(StoredEntity::value));
    }

    public CompletionStage<StorageResult<StoredEntity<T>>> saveOrUpdateAsync(T object) {
        return adapt(repository.upsertAsync(object), Function.identity());
    }

    public CompletionStage<StorageResult<StoredEntity<T>>> deleteByIdAsync(I id, long revision) {
        return adapt(repository.deleteAsync(id, revision), Function.identity());
    }

    public CompletionStage<StoragePage<T>> matchAsync(StorageQuery query) {
        return adapt(repository.queryAsync(query), LegacyRepository::values);
    }

    public CompletionStage<Long> countAsync(StoragePredicate predicate) {
        return adapt(repository.countAsync(predicate), Function.identity());
    }

    public CompletionStage<Long> countAsync() {
        return countAsync(StoragePredicate.all());
    }

    private static <V, R> CompletionStage<R> adapt(TaskHandle<V> task, Function<V, R> map) {
        return task.result().thenApply(result -> map.apply(result.orThrow()));
    }

    private static <T> StoragePage<T> values(StoragePage<StoredEntity<T>> page) {
        return new StoragePage<>(
            page.items().stream().map(StoredEntity::value).toList(),
            page.nextOffset()
        );
    }
}
