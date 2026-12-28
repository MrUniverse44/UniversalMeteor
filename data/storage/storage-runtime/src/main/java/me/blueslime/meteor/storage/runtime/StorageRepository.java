package me.blueslime.meteor.storage.runtime;

import me.blueslime.meteor.storage.api.*;
import me.blueslime.meteor.serialization.api.DataValue;
import me.blueslime.meteor.storage.codec.StorageCodec;
import me.blueslime.meteor.core.api.QuiescentScope;
import me.blueslime.meteor.core.concurrency.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.locks.*;
import java.util.function.Supplier;
import java.util.function.Consumer;

/**
 * Scoped sync and bounded async access. Close refuses to release a backend with active
 * mappings/operations.
 */
public final class StorageRepository<T, I> implements QuiescentScope {
    private final StorageCodec<T, I> codec;
    private final DocumentStore store;
    private final TaskScope tasks;
    private final Duration timeout;
    private final StorageWorkGate gate;
    private final Consumer<StorageRepository<?, ?>> retired;
    private final ReentrantLock lock = new ReentrantLock();
    private final Condition idle = lock.newCondition();
    private final ThreadLocal<Integer> depth = new ThreadLocal<>();
    private final ThreadLocal<Boolean> asynchronous = new ThreadLocal<>();
    private boolean sealed, closed, closing;
    private int active, activeAsync;

    StorageRepository(
        StorageCodec<T, I> codec,
        DocumentStore store,
        TaskScope tasks,
        Duration timeout,
        StorageWorkGate gate,
        Consumer<StorageRepository<?, ?>> retired
    ) {
        this.codec = Objects.requireNonNull(codec);
        this.store = Objects.requireNonNull(store);
        this.tasks = Objects.requireNonNull(tasks);
        this.timeout = timeout;
        this.gate = Objects.requireNonNull(gate);
        this.retired = Objects.requireNonNull(retired);
        if (store.schema() != codec.schema()) {
            throw new IllegalArgumentException("Open store with the exact codec schema");
        }
    }

    public StorageSchema schema() {
        return codec.schema();
    }

    private <V> V operation(Supplier<V> work) {
        boolean async = Boolean.TRUE.equals(asynchronous.get());
        lock.lock();
        try {
            if (sealed) {
                throw new StorageException(StorageException.Code.CLOSED, "Repository sealed");
            }
            active++;
            if (async) {
                activeAsync++;
            }
        } finally {
            lock.unlock();
        }
        Integer prior = depth.get();
        depth.set(prior == null ? 1 : prior + 1);
        try {
            return gate.invoke(work::get);
        } catch (RuntimeException ex) {
            throw ex;
        } catch (Exception ex) {
            if (ex instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            throw new StorageException(
                StorageException.Code.CODEC,
                "Storage activation callback failed",
                ex
            );
        } finally {
            if (prior == null) {
                depth.remove();
            } else {
                depth.set(prior);
            }
            lock.lock();
            try {
                active--;
                if (async) {
                    activeAsync--;
                }
                idle.signalAll();
            } finally {
                lock.unlock();
            }
        }
    }

    private StoredEntity<T> map(StorageDocument d) {
        return new StoredEntity<>(d.id(), d.revision(), codec.decode(d.data()));
    }

    /**
     * Reads and decodes the entity with the specified primary identity.
     */
    public Optional<StoredEntity<T>> find(I id) {
        return operation(() -> store.find(codec.id(id)).map(this::map));
    }

    public StorageResult<StoredEntity<T>> insert(T value) {
        return operation(() -> store.insert(codec.encode(value)).map(this::map));
    }

    public StorageResult<StoredEntity<T>> upsert(T value) {
        return operation(() -> store.upsert(codec.encode(value)).map(this::map));
    }

    /**
     * Replaces an entity only when its stored revision matches the expected revision.
     */
    public StorageResult<StoredEntity<T>> replace(T value, long expectedRevision) {
        return operation(
            () -> store.replace(codec.encode(value), OptionalLong.of(expectedRevision))
                .map(this::map)
        );
    }

    public StorageResult<StoredEntity<T>> replace(T value) {
        return operation(
            () -> store.replace(codec.encode(value), OptionalLong.empty()).map(this::map)
        );
    }

    /**
     * Applies a conditional document mutation and returns its typed result.
     */
    public StorageResult<StoredEntity<T>> mutate(I id, StorageMutation mutation) {
        return operation(() -> store.mutate(codec.id(id), mutation).map(this::map));
    }

    public StorageResult<StoredEntity<T>> delete(I id, long expectedRevision) {
        return operation(
            () -> store.delete(codec.id(id), OptionalLong.of(expectedRevision)).map(this::map)
        );
    }

    public Optional<StoredEntity<T>> lookupUnique(StorageField<?> field, DataValue value) {
        return operation(() -> store.lookupUnique(field, value).map(this::map));
    }

    public Optional<StoredEntity<T>> resolve(StorageReference ref) {
        return operation(() -> store.resolve(ref).map(this::map));
    }

    /**
     * Creates a detached reference to the entity, optionally pinned to its revision.
     */
    public StorageReference reference(StoredEntity<T> entity, boolean exactRevision) {
        return new StorageReference(
            schema().collection(),
            entity.id(),
            exactRevision ? OptionalLong.of(entity.revision()) : OptionalLong.empty()
        );
    }

    public long count(StoragePredicate predicate) {
        return operation(() -> store.count(predicate));
    }

    public long count(StoragePredicate predicate, QueryMode mode) {
        return operation(() -> store.count(predicate, mode));
    }

    public QueryPlan queryPlan(StorageQuery query) {
        return operation(() -> store.queryPlan(query));
    }

    public QueryPlan countPlan(StoragePredicate predicate) {
        return operation(() -> store.countPlan(predicate));
    }

    public boolean supportsTransactions() {
        return store.supportsTransactions();
    }

    public <R> R inTransaction(java.util.function.Function<StorageTransaction<T, I>, R> work) {
        Objects.requireNonNull(work);
        return operation(
            () -> store.inTransaction(
                view -> work.apply(new StorageTransaction<>(codec, view))
            )
        );
    }

    public <R> TaskHandle<R> inTransactionAsync(
        java.util.function.Function<StorageTransaction<T, I>, R> work
    ) {
        Objects.requireNonNull(work);
        return async(() -> inTransaction(work));
    }

    public <V> StoragePage<StoredEntity<T>> lookupSecondary(
        StorageField<V> field,
        V value,
        int limit,
        int offset,
        QueryMode mode
    ) {
        if (schema().field(field.key()) != field || !field.secondaryIdentifier()) {
            throw new IllegalArgumentException("Use a secondary field of this repository");
        }
        return query(new StorageQuery(field.eq(value), List.of(), limit, offset, mode));
    }

    /**
     * Case-insensitive literal alias lookup. Multiple matching entities stay visible. Not silently
     * unique.
     */
    public StoragePage<StoredEntity<T>> lookupAlias(
        StorageField<String> field,
        String value,
        int limit,
        int offset,
        QueryMode mode
    ) {
        if (schema().field(field.key()) != field || !field.secondaryIdentifier()) {
            throw new IllegalArgumentException("Use a secondary field of this repository");
        }
        return query(
            new StorageQuery(
                field.textEquals(value, StoragePredicate.Case.INSENSITIVE),
                List.of(),
                limit,
                offset,
                mode
            )
        );
    }

    public StoragePage<StoredEntity<T>> query(StorageQuery query) {
        return operation(
            () -> {
                var page = store.query(query);
                return new StoragePage<>(
                    page.items().stream().map(this::map).toList(),
                    page.nextOffset(),
                    page.nextCursor()
                );
            }
        );
    }

    private <V> TaskHandle<V> async(Supplier<V> work) {
        return tasks.submit(
            token -> {
                token.checkpoint();
                asynchronous.set(true);
                try {
                    return work.get();
                } finally {
                    asynchronous.remove();
                }
            }
        );
    }

    /**
     * Submits an identity lookup to the storage runtime without blocking the caller.
     */
    public TaskHandle<Optional<StoredEntity<T>>> findAsync(I id) {
        var key = operation(() -> codec.id(id));
        return async(() -> operation(() -> store.find(key).map(this::map)));
    }

    // Encode a detached immutable document before asynchronous admission. Never retain a mutable
    // entity as queued write data.
    public TaskHandle<StorageResult<StoredEntity<T>>> insertAsync(T value) {
        var data = operation(() -> codec.encode(value));
        return async(() -> operation(() -> store.insert(data).map(this::map)));
    }

    public TaskHandle<StorageResult<StoredEntity<T>>> upsertAsync(T value) {
        var data = operation(() -> codec.encode(value));
        return async(() -> operation(() -> store.upsert(data).map(this::map)));
    }

    public TaskHandle<StorageResult<StoredEntity<T>>> replaceAsync(T value, long revision) {
        var data = operation(() -> codec.encode(value));
        return async(
            () -> operation(
                () -> store.replace(data, OptionalLong.of(revision))
                    .map(this::map)
            )
        );
    }

    /**
     * Submits a conditional mutation to the storage runtime and returns its task handle.
     */
    public TaskHandle<StorageResult<StoredEntity<T>>> mutateAsync(I id, StorageMutation mutation) {
        var key = operation(() -> codec.id(id));
        return async(() -> operation(() -> store.mutate(key, mutation).map(this::map)));
    }

    public TaskHandle<StorageResult<StoredEntity<T>>> deleteAsync(I id, long revision) {
        var key = operation(() -> codec.id(id));
        return async(
            () -> operation(() -> store.delete(key, OptionalLong.of(revision)).map(this::map))
        );
    }

    public TaskHandle<Long> countAsync(StoragePredicate predicate) {
        return async(() -> count(predicate));
    }

    public TaskHandle<StoragePage<StoredEntity<T>>> queryAsync(StorageQuery query) {
        return async(() -> query(query));
    }

    @Override
    public int outstanding() {
        lock.lock();
        try {
            return active - activeAsync + tasks.outstanding();
        } finally {
            lock.unlock();
        }
    }

    @Override
    public void shutdown() {
        lock.lock();
        try {
            sealed = true;
            idle.signalAll();
        } finally {
            lock.unlock();
        }
        tasks.shutdown();
    }

    @Override
    public boolean awaitIdle(Duration duration) throws InterruptedException {
        if (depth.get() != null) {
            throw new IllegalStateException("Cannot await repository from its own callback");
        }
        long start = System.nanoTime(), budget = duration.toNanos();
        if (budget < 0) {
            throw new IllegalArgumentException("Negative timeout");
        }
        if (!tasks.awaitIdle(duration)) {
            return false;
        }
        lock.lockInterruptibly();
        try {
            long remaining = Math.max(0L, budget - Math.max(0L, System.nanoTime() - start));
            while (active != 0) {
                if (remaining <= 0) {
                    return false;
                }
                remaining = idle.awaitNanos(remaining);
            }
            return true;
        } finally {
            lock.unlock();
        }
    }

    @Override
    public void close() {
        shutdown();
        try {
            if (!awaitIdle(timeout)) {
                throw new StorageException(
                    StorageException.Code.OWNERSHIP,
                    "Storage operations still running; retry close"
                );
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new StorageException(
                StorageException.Code.OWNERSHIP,
                "Interrupted draining storage",
                ex
            );
        }
        lock.lock();
        try {
            if (closed) {
                return;
            }
            if (closing) {
                throw new IllegalStateException("Repository close already running");
            }
            closing = true;
        } finally {
            lock.unlock();
        }
        boolean done = false;
        try {
            tasks.close();
            store.close();
            done = true;
        } finally {
            lock.lock();
            try {
                closed = done;
                closing = false;
            } finally {
                lock.unlock();
            }
        }
        if (done) {
            retired.accept(this);
        }
    }
}
