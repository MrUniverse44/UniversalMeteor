package me.blueslime.meteor.storage.runtime;

import me.blueslime.meteor.core.concurrency.*;
import me.blueslime.meteor.storage.api.DocumentStore;
import me.blueslime.meteor.storage.codec.StorageCodec;
import java.time.Duration;
import java.util.*;

/**
 * Composition root for repositories. Borrows an application executor or owns a dedicated bounded
 * virtual executor.
 */
public final class StorageRuntime implements AutoCloseable {
    private final TaskExecutor worker;
    private final boolean owns;
    private final Duration timeout;
    private final Map<StorageRepository<?, ?>, DocumentStore> repositories = new LinkedHashMap<>();
    private boolean sealed;

    public StorageRuntime(TaskExecutor worker, Duration timeout) {
        this(worker, timeout, false);
    }

    private StorageRuntime(TaskExecutor worker, Duration timeout, boolean owns) {
        this.worker = Objects.requireNonNull(worker);
        this.timeout = Objects.requireNonNull(timeout);
        this.owns = owns;
        if (timeout.isNegative() || timeout.isZero()) {
            throw new IllegalArgumentException("Positive storage timeout required");
        }
        timeout.toNanos();
    }

    /**
     * Creates a storage runtime backed by a bounded virtual-thread executor.
     */
    public static StorageRuntime virtual(String name, TaskLimits limits) {
        return new StorageRuntime(TaskExecutor.io(name, limits), limits.shutdownTimeout(), true);
    }

    /**
     * Opens a typed repository for the supplied codec and document store.
     */
    public <T, I> StorageRepository<T, I> open(StorageCodec<T, I> codec, DocumentStore store) {
        return open(codec, store, StorageWorkGate.direct());
    }

    public synchronized <T, I> StorageRepository<T, I> open(
        StorageCodec<T, I> codec,
        DocumentStore store,
        StorageWorkGate gate
    ) {
        if (sealed) {
            throw new IllegalStateException("Storage runtime sealed");
        }
        if (codec.schema() != store.schema()) {
            throw new IllegalArgumentException("Store must use exact codec schema");
        }
        if (repositories.values().stream().anyMatch(existing -> existing == store)) {
            throw new IllegalArgumentException("Store already owned by runtime");
        }
        var scope = worker.openScope(codec.schema().collection().child("storage"));
        try {
            var repository = new StorageRepository<>(codec, store, scope, timeout, gate, this::remove);
            repositories.put(repository, store);
            return repository;
        } catch (RuntimeException ex) {
            scope.close();
            throw ex;
        }
    }

    private synchronized void remove(StorageRepository<?, ?> repository) {
        repositories.remove(repository);
    }

    @Override
    public void close() {
        List<StorageRepository<?, ?>> copy;
        synchronized (this) {
            sealed = true;
            copy = List.copyOf(repositories.keySet());
        }
        // Seal all first. Stop on any failed retirement and allow retry.
        copy.forEach(StorageRepository::shutdown);
        for (var repository : copy.reversed()) {
            repository.close();
            synchronized (this) {
                repositories.remove(repository);
            }
        }
        if (owns) {
            worker.close();
        }
    }
}
