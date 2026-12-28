package me.blueslime.meteor.storage.runtime;

import me.blueslime.meteor.storage.api.*;
import me.blueslime.meteor.serialization.api.DataValue;
import java.util.*;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import static me.blueslime.meteor.storage.api.StorageResult.Status.*;

/**
 * Reference document engine: immutable snapshots, write-lock single-document atomicity, commit
 * candidate before publication. Persistence subclasses must not publish partial candidates.
 */
public abstract class TransactionalDocumentStore implements DocumentStore {
    private final StorageSchema schema;
    private final StorageLimits limits;
    private final ReentrantReadWriteLock lock = new ReentrantReadWriteLock();
    private Map<StorageId, StorageDocument> documents;
    private Map<UniqueKeys.Key, StorageId> unique;
    private boolean closed;
    private long revisionClock;

    protected TransactionalDocumentStore(
        StorageSchema schema,
        StorageLimits limits,
        Collection<StorageDocument> initial
    ) {
        this(
            schema,
            limits,
            initial,
            initial.stream().mapToLong(StorageDocument::revision).max().orElse(0)
        );
    }

    protected TransactionalDocumentStore(
        StorageSchema schema,
        StorageLimits limits,
        Collection<StorageDocument> initial,
        long revisionClock
    ) {
        this.schema = Objects.requireNonNull(schema);
        this.limits = Objects.requireNonNull(limits);
        if (initial.size() > limits.maxDocuments()) {
            throw new StorageException(StorageException.Code.CAPACITY, "Document capacity");
        }
        if (revisionClock < 0) {
            throw new StorageException(
                StorageException.Code.CORRUPT_DATA,
                "Negative collection revision"
            );
        }
        this.revisionClock = revisionClock;
        var map = new LinkedHashMap<StorageId, StorageDocument>();
        var revisions = new HashSet<Long>();
        for (var doc : initial) {
            validate(doc.data());
            if (doc.revision() > revisionClock
                || !revisions.add(doc.revision())
                || map.putIfAbsent(doc.id(), doc) != null) {
                throw new StorageException(
                    StorageException.Code.CORRUPT_DATA,
                    "Duplicate identity/revision or invalid collection revision"
                );
            }
        }
        documents = Map.copyOf(map);
        var refs = new LinkedHashMap<UniqueKeys.Key, StorageId>();
        for (var doc : documents.values()) {
            for (var key : UniqueKeys.project(schema, doc.data())) {
                if (refs.putIfAbsent(key, doc.id()) != null) {
                    throw new StorageException(
                        StorageException.Code.CORRUPT_DATA,
                        "Duplicate unique secondary key in persisted collection"
                    );
                }
            }
        }
        unique = Map.copyOf(refs);
    }

    @Override
    public StorageSchema schema() {
        return schema;
    }

    protected StorageLimits limits() {
        return limits;
    }

    protected abstract void persist(
        Map<StorageId, StorageDocument> candidate,
        long candidateRevision
    );

    protected void release() {}

    private void requireOpen() {
        if (closed) {
            throw new StorageException(StorageException.Code.CLOSED, "Storage store closed");
        }
    }

    private StorageId validate(DataValue.ObjectValue value) {
        limits.documentLimits().validate(value);
        return schema.validate(value);
    }

    private void commit(StorageId id, StorageDocument document, long candidateRevision) {
        var copy = new LinkedHashMap<>(documents);
        if (document == null) {
            copy.remove(id);
        } else {
            copy.put(id, document);
        }
        var candidate = Collections.unmodifiableMap(copy);
        var next = new LinkedHashMap<>(unique);
        var old = documents.get(id);
        if (old != null) {
            for (var key : UniqueKeys.project(schema, old.data())) {
                next.remove(key, id);
            }
        }
        if (document != null) {
            for (var key : UniqueKeys.project(schema, document.data())) {
                var prior = next.putIfAbsent(key, id);
                if (prior != null && !prior.equals(id)) {
                    throw new StorageException(
                        StorageException.Code.CONSTRAINT,
                        "Unique secondary key or alias already claimed"
                    );
                }
            }
        }
        persist(candidate, candidateRevision); // failure leaves old committed map and clock intact
        documents = candidate;
        unique = Map.copyOf(next);
        revisionClock = candidateRevision;
    }

    @Override
    public Optional<StorageDocument> find(StorageId id) {
        lock.readLock().lock();
        try {
            requireOpen();
            return Optional.ofNullable(documents.get(Objects.requireNonNull(id)));
        } finally {
            lock.readLock().unlock();
        }
    }

    @Override
    public Optional<StorageDocument> lookupUnique(StorageField<?> field, DataValue value) {
        lock.readLock().lock();
        try {
            requireOpen();
            if (schema.field(field.key()) != field) {
                throw new IllegalArgumentException("Use exact schema field");
            }
            var id = unique.get(UniqueKeys.lookup(field, value));
            return id == null
                ? Optional.empty()
                : Optional.of(Objects.requireNonNull(documents.get(id)));
        } finally {
            lock.readLock().unlock();
        }
    }

    @Override
    public boolean supportsAtomicBatch() {
        return true;
    }

    @Override
    public StorageBatch.Result batch(StorageBatch batch) {
        lock.writeLock().lock();
        try {
            requireOpen();
            long bytes = 0;
            for (var edit : batch.edits()) {
                DataValue.ObjectValue value = switch (edit) {
                case StorageBatch.Insert i -> i.value();
                case StorageBatch.Replace r -> r.value();
                case StorageBatch.Delete d -> null;
                };
                if (value != null) {
                    validate(value);
                    bytes += StorageEncoding.bytes(
                        new me.blueslime.meteor.serialization.json.JsonFormat(
                            limits.documentLimits(),
                            false
                        )
                            .encode(value)
                    );
                    if (bytes > BatchSupport.MAX_PAYLOAD_BYTES) {
                        throw new StorageException(
                            StorageException.Code.CAPACITY,
                            "Bulk payload budget"
                        );
                    }
                }
            }
            var plan = BatchSupport.plan(
                batch,
                documents,
                revisionClock,
                documents.size(),
                limits.maxDocuments()
            );
            if (!plan.result().committed()) {
                return plan.result();
            }
            var rows = new LinkedHashMap<>(documents);
            var keys = new LinkedHashMap<>(unique);
            for (var change : plan.changes()) {
                if (change.old() != null) {
                    for (var key : UniqueKeys.project(schema, change.old().data())) {
                        keys.remove(key, change.id());
                    }
                }
            }
            for (var change : plan.changes()) {
                if (change.next() == null) {
                    rows.remove(change.id());
                    continue;
                }
                for (var key : UniqueKeys.project(schema, change.next().data())) {
                    if (keys.putIfAbsent(key, change.id()) != null) {
                        throw new StorageException(
                            StorageException.Code.CONSTRAINT,
                            "Unique secondary key or alias already claimed"
                        );
                    }
                }
                rows.put(change.id(), change.next());
            }
            if (!plan.changes().isEmpty()) {
                var candidate = Collections.unmodifiableMap(rows);
                persist(candidate, plan.clock());
                documents = candidate;
                unique = Map.copyOf(keys);
                revisionClock = plan.clock();
            }
            return plan.result();
        } finally {
            lock.writeLock().unlock();
        }
    }

    @Override
    public StorageResult<StorageDocument> insert(DataValue.ObjectValue value) {
        lock.writeLock().lock();
        try {
            requireOpen();
            var id = validate(value);
            var old = documents.get(id);
            if (old != null) {
                return StorageResult.of(CONFLICT, old, old);
            }
            if (documents.size() >= limits.maxDocuments()) {
                throw new StorageException(StorageException.Code.CAPACITY, "Collection full");
            }
            var revision = nextRevision();
            var inserted = new StorageDocument(id, revision, value);
            commit(id, inserted, revision);
            return StorageResult.of(APPLIED, null, inserted);
        } finally {
            lock.writeLock().unlock();
        }
    }

    @Override
    public StorageResult<StorageDocument> upsert(DataValue.ObjectValue value) {
        lock.writeLock().lock();
        try {
            requireOpen();
            var id = validate(value);
            var old = documents.get(id);
            if (old == null && documents.size() >= limits.maxDocuments()) {
                throw new StorageException(StorageException.Code.CAPACITY, "Collection full");
            }
            if (old != null && old.data().equals(value)) {
                return StorageResult.of(NO_CHANGE, old, old);
            }
            var revision = nextRevision();
            var next = new StorageDocument(id, revision, value);
            commit(id, next, revision);
            return StorageResult.of(APPLIED, old, next);
        } finally {
            lock.writeLock().unlock();
        }
    }

    private static void validateExpected(OptionalLong expected) {
        Objects.requireNonNull(expected);
        if (expected.isPresent() && expected.getAsLong() < 1) {
            throw new IllegalArgumentException("Invalid revision");
        }
    }

    private static boolean conflicts(StorageDocument old, OptionalLong expected) {
        return expected.isPresent() && old.revision() != expected.getAsLong();
    }

    @Override
    public StorageResult<StorageDocument> replace(
        DataValue.ObjectValue value,
        OptionalLong expected
    ) {
        lock.writeLock().lock();
        try {
            requireOpen();
            validateExpected(expected);
            var id = validate(value);
            var old = documents.get(id);
            if (old == null) {
                return StorageResult.of(NOT_FOUND, null, null);
            }
            if (conflicts(old, expected)) {
                return StorageResult.of(CONFLICT, old, old);
            }
            if (old.data().equals(value)) {
                return StorageResult.of(NO_CHANGE, old, old);
            }
            var revision = nextRevision();
            var next = new StorageDocument(id, revision, value);
            commit(id, next, revision);
            return StorageResult.of(APPLIED, old, next);
        } finally {
            lock.writeLock().unlock();
        }
    }

    @Override
    public StorageResult<StorageDocument> mutate(StorageId id, StorageMutation mutation) {
        lock.writeLock().lock();
        try {
            requireOpen();
            Objects.requireNonNull(id);
            Objects.requireNonNull(mutation);
            DocumentEvaluator.validate(schema, mutation.condition(), limits);
            var old = documents.get(id);
            if (old == null) {
                return StorageResult.of(NOT_FOUND, null, null);
            }
            if (conflicts(old, mutation.expectedRevision())) {
                return StorageResult.of(CONFLICT, old, old);
            }
            if (!DocumentEvaluator.matches(old.data(), mutation.condition())) {
                return StorageResult.of(CONDITION_FAILED, old, old);
            }
            var data = DocumentEvaluator.mutate(schema, old.data(), mutation, limits);
            if (data.equals(old.data())) {
                return StorageResult.of(NO_CHANGE, old, old);
            }
            var revision = nextRevision();
            var next = new StorageDocument(id, revision, data);
            commit(id, next, revision);
            return StorageResult.of(APPLIED, old, next);
        } finally {
            lock.writeLock().unlock();
        }
    }

    @Override
    public StorageResult<StorageDocument> delete(StorageId id, OptionalLong expected) {
        lock.writeLock().lock();
        try {
            requireOpen();
            validateExpected(expected);
            var old = documents.get(Objects.requireNonNull(id));
            if (old == null) {
                return StorageResult.of(NOT_FOUND, null, null);
            }
            if (conflicts(old, expected)) {
                return StorageResult.of(CONFLICT, old, old);
            }
            commit(id, null, nextRevision());
            return StorageResult.of(APPLIED, old, null);
        } finally {
            lock.writeLock().unlock();
        }
    }

    @Override
    public long count(StoragePredicate predicate) {
        Objects.requireNonNull(predicate);
        Map<StorageId, StorageDocument> snapshot;
        lock.readLock().lock();
        try {
            requireOpen();
            snapshot = documents;
        } finally {
            lock.readLock().unlock();
        }
        DocumentEvaluator.validate(schema, predicate, limits);
        return snapshot.values().stream()
            .filter(d -> DocumentEvaluator.matches(d.data(), predicate))
            .count();
    }

    @Override
    public StoragePage<StorageDocument> query(StorageQuery query) {
        Objects.requireNonNull(query);
        if (query.mode() == QueryMode.REQUIRE_NATIVE) {
            throw new StorageException(
                StorageException.Code.UNSUPPORTED,
                "Reference engine has no remote native query planner"
            );
        }
        Map<StorageId, StorageDocument> snapshot;
        lock.readLock().lock();
        try {
            requireOpen();
            snapshot = documents;
        } finally {
            lock.readLock().unlock();
        }
        if (query.limit() > limits.maxPageSize()
            || query.order().size() > limits.maxPredicateNodes()) {
            throw new StorageException(StorageException.Code.CAPACITY, "Query page/order limit");
        }
        DocumentEvaluator.validate(schema, query.filter(), limits);
        var ordering = DocumentEvaluator.comparator(schema, query.order());
        var matched = snapshot.values().stream()
            .filter(d -> DocumentEvaluator.matches(d.data(), query.filter()))
            .toList();
        for (var doc : matched) {
            for (var item : query.order()) {
                DocumentEvaluator.validateSortValue(doc.data().values().get(item.key()));
            }
        }
        var matches = matched.stream().sorted(ordering).toList();
        int from = Math.min(query.offset(), matches.size()),
            to = (int) Math.min((long) from + query.limit(), matches.size());
        return DocumentEvaluator.page(
            schema,
            query,
            matches.subList(from, to),
            to < matches.size() ? OptionalInt.of(to) : OptionalInt.empty()
        );
    }

    private long nextRevision() {
        try {
            return Math.incrementExact(revisionClock);
        } catch (ArithmeticException ex) {
            throw new StorageException(StorageException.Code.CAPACITY, "Revision overflow", ex);
        }
    }

    @Override
    public void close() {
        lock.writeLock().lock();
        try {
            if (!closed) {
                release();
                closed = true;
                documents = Map.of();
            }
        } finally {
            lock.writeLock().unlock();
        }
    }
}
