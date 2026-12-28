package me.blueslime.meteor.storage.api;

import me.blueslime.meteor.serialization.api.DataValue;
import java.util.Optional;
import java.util.OptionalLong;

/**
 * Neutral engine contract: atomic per-document revisions and conditional mutation, not
 * multi-document transactions.
 */
public interface DocumentStore extends AutoCloseable {
    StorageSchema schema();

    /**
     * Finds a document by primary identity. An empty result indicates absence.
     */
    Optional<StorageDocument> find(StorageId id);

    /**
     * Inserts a document only if its primary identity is not already present.
     */
    StorageResult<StorageDocument> insert(DataValue.ObjectValue value);

    /**
     * Inserts or replaces the document identified by its primary identity.
     */
    StorageResult<StorageDocument> upsert(DataValue.ObjectValue value);

    /**
     * Replaces a document with optional optimistic revision checking.
     */
    StorageResult<StorageDocument> replace(
        DataValue.ObjectValue value,
        OptionalLong expectedRevision
    );

    /**
     * Applies the supplied conditional mutation atomically to a single document.
     */
    StorageResult<StorageDocument> mutate(StorageId id, StorageMutation mutation);

    /**
     * Deletes the document if it exists and the optional revision matches.
     */
    StorageResult<StorageDocument> delete(StorageId id, OptionalLong expectedRevision);

    long count(StoragePredicate predicate);

    /**
     * Executes the specified filter, ordering and pagination according to engine capabilities.
     */
    StoragePage<StorageDocument> query(StorageQuery query);

    default QueryPlan queryPlan(StorageQuery query) {
        return QueryPlan.BOUNDED_SCAN;
    }

    default QueryPlan countPlan(StoragePredicate predicate) {
        return QueryPlan.BOUNDED_SCAN;
    }

    default long count(StoragePredicate predicate, QueryMode mode) {
        if (mode == QueryMode.REQUIRE_NATIVE
            && countPlan(predicate) != QueryPlan.NATIVE
            && countPlan(predicate) != QueryPlan.DIRECT_IDENTITIES) {
            throw new StorageException(
                StorageException.Code.UNSUPPORTED,
                "Count requires a bounded scan on this engine"
            );
        }
        return count(predicate);
    }

    /** Optional application transaction: use only the supplied transaction view synchronously. */
    default boolean supportsTransactions() {
        return false;
    }

    /**
     * Reports whether the engine supports atomic bulk writes.
     */
    default boolean supportsAtomicBatch() {
        return false;
    }

    /**
     * Executes an atomic batch on engines that advertise support for this operation.
     */
    default StorageBatch.Result batch(StorageBatch batch) {
        throw new StorageException(
            StorageException.Code.UNSUPPORTED,
            "Engine lacks atomic bulk writes"
        );
    }

    /**
     * Runs work against a transaction-scoped document store when supported.
     * The supplied view is valid only during the synchronous callback.
     */
    default <R> R inTransaction(java.util.function.Function<DocumentStore, R> work) {
        throw new StorageException(
            StorageException.Code.UNSUPPORTED,
            "Engine lacks multi-document transactions"
        );
    }

    /** Exact/normalized alias index lookup (null/missing are not unique values). */
    default Optional<StorageDocument> lookupUnique(StorageField<?> field, DataValue value) {
        throw new StorageException(StorageException.Code.UNSUPPORTED, "Unique lookup unsupported");
    }

    default Optional<StorageDocument> resolve(StorageReference reference) {
        if (!schema().collection().equals(reference.collection())) {
            throw new IllegalArgumentException("Reference collection mismatch");
        }
        return find(reference.id())
            .filter(
                d -> reference.revision().isEmpty()
                    || d.revision() == reference.revision().getAsLong()
            );
    }

    @Override
    void close();
}
