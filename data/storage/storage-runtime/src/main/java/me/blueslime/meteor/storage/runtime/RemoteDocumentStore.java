package me.blueslime.meteor.storage.runtime;

import me.blueslime.meteor.storage.api.*;
import me.blueslime.meteor.serialization.api.DataValue;
import java.util.*;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import static me.blueslime.meteor.storage.api.StorageResult.Status.*;

/**
 * Shared remotely persisted document semantics. Backend CAS must check the exact revision (0 =
 * absent), enforce collection capacity atomically, and return a fresh durable revision on success
 * (including delete). 0 denotes conflict, never transport/commit failure.
 */
public final class RemoteDocumentStore implements DocumentStore {
    public interface Backend extends AutoCloseable {
        Optional<StorageDocument> read(StorageId id);

        List<StorageDocument> scan(int maximum);

        default OptionalLong countAll() {
            return OptionalLong.empty();
        }

        default boolean supportsCount(StoragePredicate predicate) {
            return false;
        }

        default boolean supportsQuery(StorageQuery query) {
            return false;
        }

        default OptionalLong count(StoragePredicate predicate) {
            return OptionalLong.empty();
        }

        default Optional<StoragePage<StorageDocument>> query(StorageQuery query) {
            return Optional.empty();
        }

        /** Exact bounded indexed candidates without a server-side order/page contract. */
        default boolean supportsCandidates(StoragePredicate predicate) {
            return false;
        }

        default Optional<List<StorageDocument>> candidates(
            StoragePredicate predicate,
            int maximum
        ) {
            return Optional.empty();
        }

        default boolean supportsTransactions() {
            return false;
        }

        default <R> R transaction(java.util.function.Function<Backend, R> work) {
            throw new StorageException(
                StorageException.Code.UNSUPPORTED,
                "No transaction capability"
            );
        }

        default boolean supportsAtomicBatch() {
            return false;
        }

        default StorageBatch.Result batch(StorageBatch batch, int max) {
            throw new StorageException(
                StorageException.Code.UNSUPPORTED,
                "Atomic bulk unsupported"
            );
        }

        default Optional<StorageDocument> lookupUnique(UniqueKeys.Key key) {
            throw new StorageException(
                StorageException.Code.UNSUPPORTED,
                "Unique index unsupported"
            );
        }

        default boolean supportsGroup(List<Backend> backends) {
            return false;
        }

        default <R> R group(
            List<Backend> backends,
            java.util.function.Function<List<Backend>, R> work
        ) {
            throw new StorageException(
                StorageException.Code.UNSUPPORTED,
                "Shared-resource group transaction unsupported"
            );
        }

        long write(
            StorageId id,
            long expectedRevision,
            DataValue.ObjectValue replacement,
            int maxDocuments
        );

        @Override
        void close();
    }

    private final StorageSchema schema;
    private final StorageLimits limits;
    private final Backend backend;
    private final int attempts;
    private final ReentrantReadWriteLock lifecycle = new ReentrantReadWriteLock();
    private boolean closed;

    public RemoteDocumentStore(StorageSchema schema, StorageLimits limits, Backend backend) {
        this(schema, limits, backend, 32);
    }

    public RemoteDocumentStore(
        StorageSchema schema,
        StorageLimits limits,
        Backend backend,
        int attempts
    ) {
        this.schema = Objects.requireNonNull(schema);
        this.limits = Objects.requireNonNull(limits);
        this.backend = Objects.requireNonNull(backend);
        if (attempts < 1 || attempts > 1024) {
            throw new IllegalArgumentException("CAS retry bounds");
        }
        this.attempts = attempts;
    }

    @Override
    public StorageSchema schema() {
        return schema;
    }

    private <T> T operation(java.util.function.Supplier<T> body) {
        lifecycle.readLock().lock();
        try {
            if (closed) {
                throw new StorageException(StorageException.Code.CLOSED, "Remote store closed");
            }
            return body.get();
        } finally {
            lifecycle.readLock().unlock();
        }
    }

    private StorageId validate(DataValue.ObjectValue doc) {
        limits.documentLimits().validate(doc);
        return schema.validate(doc);
    }

    private StorageDocument valid(StorageDocument doc) {
        try {
            if (!validate(doc.data()).equals(doc.id())) {
                throw new IllegalArgumentException("ID mismatch");
            }
            return doc;
        } catch (RuntimeException ex) {
            throw new StorageException(
                StorageException.Code.CORRUPT_DATA,
                "Invalid stored record",
                ex
            );
        }
    }

    private StorageDocument read(StorageId id) {
        var doc = backend.read(Objects.requireNonNull(id)).map(this::valid).orElse(null);
        if (doc != null && !doc.id().equals(id)) {
            throw new StorageException(StorageException.Code.CORRUPT_DATA, "Backend ID mismatch");
        }
        return doc;
    }

    public Optional<StorageDocument> find(StorageId id) {
        return operation(() -> Optional.ofNullable(read(id)));
    }

    private enum Mode {
        INSERT,
        UPSERT,
        REPLACE,
        DELETE,
        MUTATE
    }

    private static void expected(OptionalLong rev) {
        Objects.requireNonNull(rev);
        if (rev.isPresent() && rev.getAsLong() < 1) {
            throw new IllegalArgumentException("Invalid expected revision");
        }
    }

    private StorageResult<StorageDocument> change(
        StorageId id,
        DataValue.ObjectValue value,
        OptionalLong exp,
        Mode mode,
        StorageMutation mutation
    ) {
        expected(exp);
        if (mutation != null) {
            DocumentEvaluator.validate(schema, mutation.condition(), limits);
        }
        return operation(
            () -> {
                for (int attempt = 0; attempt < attempts; attempt++) {
                    var old = read(id);
                    if (mode == Mode.INSERT && old != null) {
                        return StorageResult.of(CONFLICT, old, old);
                    }
                    if (old == null && mode != Mode.UPSERT && mode != Mode.INSERT) {
                        return StorageResult.of(NOT_FOUND, null, null);
                    }
                    if (exp.isPresent() && (old == null || old.revision() != exp.getAsLong())) {
                        return StorageResult.of(CONFLICT, old, old);
                    }
                    var next = value;
                    if (mode == Mode.MUTATE) {
                        if (!DocumentEvaluator.matches(old.data(), mutation.condition())) {
                            return StorageResult.of(CONDITION_FAILED, old, old);
                        }
                        next = DocumentEvaluator.mutate(schema, old.data(), mutation, limits);
                    }
                    if (next != null && old != null && next.equals(old.data())) {
                        return StorageResult.of(NO_CHANGE, old, old);
                    }
                    long revision = backend.write(
                        id,
                        old == null ? 0 : old.revision(),
                        next,
                        limits.maxDocuments()
                    );
                    if (revision == 0) {
                        continue;
                    }
                    if (revision < 1 || old != null && revision <= old.revision()) {
                        throw new StorageException(
                            StorageException.Code.CORRUPT_DATA,
                            "Nonmonotonic committed revision"
                        );
                    }
                    return StorageResult.of(
                        APPLIED,
                        old,
                        next == null ? null : new StorageDocument(id, revision, next)
                    );
                }
                var latest = read(id);
                return StorageResult.of(CONFLICT, latest, latest);
            }
        );
    }

    public StorageResult<StorageDocument> insert(DataValue.ObjectValue doc) {
        return change(validate(doc), doc, OptionalLong.empty(), Mode.INSERT, null);
    }

    public StorageResult<StorageDocument> upsert(DataValue.ObjectValue doc) {
        return change(validate(doc), doc, OptionalLong.empty(), Mode.UPSERT, null);
    }

    public StorageResult<StorageDocument> replace(
        DataValue.ObjectValue doc,
        OptionalLong revision
    ) {
        return change(validate(doc), doc, revision, Mode.REPLACE, null);
    }

    public StorageResult<StorageDocument> delete(StorageId id, OptionalLong revision) {
        return change(id, null, revision, Mode.DELETE, null);
    }

    public StorageResult<StorageDocument> mutate(StorageId id, StorageMutation mutation) {
        Objects.requireNonNull(mutation);
        return change(id, null, mutation.expectedRevision(), Mode.MUTATE, mutation);
    }

    private List<StorageDocument> scan() {
        var records = backend.scan(limits.maxDocuments());
        if (records.size() > limits.maxDocuments()) {
            throw new StorageException(StorageException.Code.CAPACITY, "Remote scan limit");
        }
        var seen = new HashSet<StorageId>();
        var revisions = new HashSet<Long>();
        var out = new ArrayList<StorageDocument>(records.size());
        for (var doc : records) {
            var checked = valid(doc);
            if (!seen.add(doc.id()) || !revisions.add(doc.revision())) {
                throw new StorageException(
                    StorageException.Code.CORRUPT_DATA,
                    "Duplicate ID/revision"
                );
            }
            out.add(checked);
        }
        return out;
    }

    /**
     * Conservative finite ID domain: AND can intersect its known constraints. OR requires all
     * branches constrained. Never treats NOT or an arbitrary predicate as finite.
     */
    private Optional<Set<StorageId>> identities(StoragePredicate predicate) {
        if (predicate instanceof StoragePredicate.Compare c
            && c.key().equals("_id")
            && c.operator() == StoragePredicate.Operator.EQ) {
            return Optional.of(
                c.operand() == DataValue.nil() ? Set.of() : Set.of(new StorageId(c.operand()))
            );
        }
        if (predicate instanceof StoragePredicate.In in && in.key().equals("_id")) {
            var ids = new HashSet<StorageId>();
            for (var value : in.values()) {
                if (value != DataValue.nil()) {
                    ids.add(new StorageId(value));
                }
            }
            return Optional.of(ids);
        }
        if (predicate instanceof StoragePredicate.And and) {
            Set<StorageId> found = null;
            for (var term : and.terms()) {
                var ids = identities(term);
                if (ids.isPresent()) {
                    if (found == null) {
                        found = new HashSet<>(ids.get());
                    } else {
                        found.retainAll(ids.get());
                    }
                }
            }
            return Optional.ofNullable(found);
        }
        if (predicate instanceof StoragePredicate.Or or) {
            var found = new HashSet<StorageId>();
            for (var term : or.terms()) {
                var ids = identities(term);
                if (ids.isEmpty()) {
                    return Optional.empty();
                }
                found.addAll(ids.get());
                if (found.size() > limits.maxPredicateNodes()) {
                    return Optional.empty();
                }
            }
            return Optional.of(found);
        }
        return Optional.empty();
    }

    private Optional<Set<StorageId>> boundedIdentities(StoragePredicate predicate) {
        return identities(predicate).filter(ids -> ids.size() <= limits.maxPredicateNodes());
    }

    /**
     * Push only logically necessary constraints. Never drop an unmatched OR/NOT branch. A bounded
     * residual evaluation then preserves the reference semantics exactly.
     */
    private Optional<StoragePredicate> pushed(StoragePredicate p) {
        if (p instanceof StoragePredicate.All) {
            return Optional.empty();
        }
        if (backend.supportsCandidates(p) || backend.supportsQuery(StorageQuery.where(p))) {
            return Optional.of(p);
        }
        if (p instanceof StoragePredicate.And and) {
            var terms = and.terms().stream().map(this::pushed).flatMap(Optional::stream).toList();
            if (terms.isEmpty()) {
                return Optional.empty();
            }
            var combined = terms.size() == 1 ? terms.getFirst() : new StoragePredicate.And(terms);
            return Optional.of(
                backend.supportsCandidates(combined)
                    || backend.supportsQuery(StorageQuery.where(combined))
                        ? combined
                        : terms.getFirst()
            );
        }
        if (p instanceof StoragePredicate.Or or) {
            var terms = new ArrayList<StoragePredicate>();
            for (var term : or.terms()) {
                var candidate = pushed(term);
                if (candidate.isEmpty()) {
                    return Optional.empty();
                }
                terms.add(candidate.get());
            }
            var combined = new StoragePredicate.Or(terms);
            return backend.supportsCandidates(combined)
                || backend.supportsQuery(StorageQuery.where(combined))
                    ? Optional.of(combined)
                    : Optional.empty();
        }
        return Optional.empty();
    }

    private List<StorageDocument> candidates(StoragePredicate predicate) {
        var known = boundedIdentities(predicate);
        if (known.isPresent()) {
            var out = new ArrayList<StorageDocument>();
            for (var id : known.get()) {
                var d = read(id);
                if (d != null) {
                    out.add(d);
                }
            }
            return out;
        }
        var filter = pushed(predicate);
        if (filter.isPresent()) {
            // Internal one-pass candidate retrieval uses the existing scan budget, not user page
            // size.
            int maximum = Math.min(limits.maxDocuments(), Integer.MAX_VALUE - 1);
            var q = new StorageQuery(filter.get(), List.of(), maximum, 0, QueryMode.REQUIRE_NATIVE);
            if (backend.supportsCandidates(filter.get())) {
                var rows = backend.candidates(filter.get(), maximum)
                    .orElseThrow(
                        () -> new StorageException(
                            StorageException.Code.CORRUPT_DATA,
                            "Backend advertised unsupported candidates"
                        )
                    );
                if (rows.size() > maximum) {
                    throw new StorageException(
                        StorageException.Code.CAPACITY,
                        "Native candidate scan document budget"
                    );
                }
                var ids = new HashSet<StorageId>();
                for (var row : rows) {
                    valid(row);
                    if (!ids.add(row.id())
                        || !DocumentEvaluator.matches(row.data(), filter.get())) {
                        throw new StorageException(
                            StorageException.Code.CORRUPT_DATA,
                            "Native candidates disagree with reference semantics"
                        );
                    }
                }
                return rows;
            }
            if (backend.supportsQuery(q)) {
                var page = backend.query(q)
                    .orElseThrow(
                        () -> new StorageException(
                            StorageException.Code.CORRUPT_DATA,
                            "Backend advertised unsupported candidate query"
                        )
                    );
                if (page.items().size() > maximum || page.nextOffset().isPresent()) {
                    throw new StorageException(
                        StorageException.Code.CAPACITY,
                        "Native candidate scan document budget"
                    );
                }
                var ids = new HashSet<StorageId>();
                var rows = new ArrayList<StorageDocument>();
                for (var row : page.items()) {
                    valid(row);
                    if (!ids.add(row.id())
                        || !DocumentEvaluator.matches(row.data(), filter.get())) {
                        throw new StorageException(
                            StorageException.Code.CORRUPT_DATA,
                            "Native candidate query disagrees with reference semantics"
                        );
                    }
                    rows.add(row);
                }
                return rows;
            }
        }
        return scan();
    }

    private QueryPlan countPlanChecked(StoragePredicate p) {
        return boundedIdentities(p).isPresent()
            ? QueryPlan.DIRECT_IDENTITIES
            : backend.supportsCount(p)
                ? QueryPlan.NATIVE
                : pushed(p).isPresent()
                    ? QueryPlan.NATIVE_CANDIDATES
                    : QueryPlan.BOUNDED_SCAN;
    }

    @Override
    public QueryPlan countPlan(StoragePredicate p) {
        return operation(
            () -> {
                DocumentEvaluator.validate(schema, p, limits);
                return countPlanChecked(p);
            }
        );
    }

    @Override
    public QueryPlan queryPlan(StorageQuery query) {
        return operation(
            () -> {
                validateQuery(query);
                return queryPlanChecked(query);
            }
        );
    }

    private QueryPlan queryPlanChecked(StorageQuery query) {
        return boundedIdentities(query.filter()).isPresent()
            ? QueryPlan.DIRECT_IDENTITIES
            : backend.supportsQuery(query)
                ? QueryPlan.NATIVE
                : pushed(query.filter()).isPresent()
                    ? QueryPlan.NATIVE_CANDIDATES
                    : QueryPlan.BOUNDED_SCAN;
    }

    private long checkedCount(long n) {
        if (n < 0 || n > limits.maxDocuments()) {
            throw new StorageException(
                StorageException.Code.CAPACITY,
                "Remote count outside limits"
            );
        }
        return n;
    }

    public long count(StoragePredicate predicate) {
        return count(predicate, QueryMode.ALLOW_BOUNDED_SCAN);
    }

    @Override
    public long count(StoragePredicate predicate, QueryMode mode) {
        return operation(
            () -> {
                DocumentEvaluator.validate(schema, predicate, limits);
                Objects.requireNonNull(mode);
                if (boundedIdentities(predicate).isPresent()) {
                    return candidates(predicate).stream()
                        .filter(d -> DocumentEvaluator.matches(d.data(), predicate))
                        .count();
                }
                if (predicate instanceof StoragePredicate.All) {
                    var n = backend.countAll();
                    if (n.isPresent()) {
                        return checkedCount(n.getAsLong());
                    }
                }
                if (backend.supportsCount(predicate)) {
                    var n = backend.count(predicate);
                    if (n.isPresent()) {
                        return checkedCount(n.getAsLong());
                    }
                    throw new StorageException(
                        StorageException.Code.CORRUPT_DATA,
                        "Backend advertised unsupported count"
                    );
                }
                if (mode == QueryMode.REQUIRE_NATIVE) {
                    throw new StorageException(
                        StorageException.Code.UNSUPPORTED,
                        "Count requires bounded scan; declare scalar indexes or allow scan explicitly"
                    );
                }
                return candidates(predicate).stream()
                    .filter(d -> DocumentEvaluator.matches(d.data(), predicate))
                    .count();
            }
        );
    }

    private Comparator<StorageDocument> validateQuery(StorageQuery query) {
        if (query.limit() > limits.maxPageSize()
            || query.order().size() > limits.maxPredicateNodes()) {
            throw new StorageException(StorageException.Code.CAPACITY, "Query limit");
        }
        DocumentEvaluator.validate(schema, query.filter(), limits);
        return DocumentEvaluator.comparator(schema, query.order());
    }

    public StoragePage<StorageDocument> query(StorageQuery query) {
        return operation(
            () -> {
                var cmp = validateQuery(query);
                var plan = queryPlanChecked(query);
                if (plan == QueryPlan.NATIVE) {
                    var page = backend.query(query)
                        .orElseThrow(
                            () -> new StorageException(
                                StorageException.Code.CORRUPT_DATA,
                                "Backend advertised unsupported query"
                            )
                        );
                    if (page.items().size() > query.limit()
                        || page.nextOffset().isPresent()
                            && (page.items().size() != query.limit()
                                || page.nextOffset().getAsInt() != (long) query.offset() + query.limit())) {
                        throw new StorageException(
                            StorageException.Code.CORRUPT_DATA,
                            "Invalid native page"
                        );
                    }
                    var seen = new HashSet<StorageId>();
                    StorageDocument previous = null;
                    for (var row : page.items()) {
                        valid(row);
                        if (!seen.add(row.id())
                            || !DocumentEvaluator.matches(row.data(), query.filter())
                            || previous != null && cmp.compare(previous, row) > 0) {
                            throw new StorageException(
                                StorageException.Code.CORRUPT_DATA,
                                "Native query disagrees with reference semantics"
                            );
                        }
                        previous = row;
                    }
                    return DocumentEvaluator.page(
                        schema,
                        query,
                        page.items(),
                        page.nextOffset()
                    );
                }
                if (plan != QueryPlan.NATIVE
                    && plan != QueryPlan.DIRECT_IDENTITIES
                    && query.mode() == QueryMode.REQUIRE_NATIVE) {
                    throw new StorageException(
                        StorageException.Code.UNSUPPORTED,
                        "Query requires bounded scan; declare scalar indexes or allow scan explicitly"
                    );
                }
                var matching = candidates(query.filter()).stream()
                    .filter(
                        d -> DocumentEvaluator.matches(
                            d.data(),
                            query.filter()
                        )
                    )
                    .toList();
                for (var doc : matching) {
                    for (var order : query.order()) {
                        DocumentEvaluator.validateSortValue(
                            doc.data().values().get(order.key())
                        );
                    }
                }
                var sorted = matching.stream().sorted(cmp).toList();
                int from = Math.min(query.offset(), sorted.size()),
                    to = (int) Math.min((long) from + query.limit(), sorted.size());
                return DocumentEvaluator.page(
                    schema,
                    query,
                    sorted.subList(from, to),
                    to < sorted.size() ? OptionalInt.of(to) : OptionalInt.empty()
                );
            }
        );
    }

    @Override
    public boolean supportsAtomicBatch() {
        return backend.supportsAtomicBatch();
    }

    @Override
    public StorageBatch.Result batch(StorageBatch batch) {
        return operation(
            () -> {
                Objects.requireNonNull(batch);
                if (!backend.supportsAtomicBatch()) {
                    throw new StorageException(
                        StorageException.Code.UNSUPPORTED,
                        "Atomic bulk unsupported"
                    );
                }
                for (var edit : batch.edits()) {
                    switch (edit) {
                    case StorageBatch.Insert insert -> validate(insert.value());
                    case StorageBatch.Replace replace -> validate(replace.value());
                    case StorageBatch.Delete ignored -> {
                    }
                    }
                }
                var result = backend.batch(batch, limits.maxDocuments());
                if (result.committed() && result.items().size() != batch.edits().size()
                    || !result.committed()
                        && result.conflictIndex().orElse(-1) >= batch.edits().size()) {
                    throw new StorageException(
                        StorageException.Code.CORRUPT_DATA,
                        "Malformed batch result"
                    );
                }
                return result;
            }
        );
    }

    @Override
    public Optional<StorageDocument> lookupUnique(StorageField<?> field, DataValue value) {
        return operation(
            () -> {
                if (schema.field(field.key()) != field) {
                    throw new IllegalArgumentException("Use exact schema field");
                }
                var key = UniqueKeys.lookup(field, value);
                var found = backend.lookupUnique(key).map(this::valid);
                if (found.isPresent()
                    && !UniqueKeys.project(schema, found.get().data()).contains(key)) {
                    throw new StorageException(
                        StorageException.Code.CORRUPT_DATA,
                        "Unique reference disagrees with stored document"
                    );
                }
                return found;
            }
        );
    }

    @Override
    public boolean supportsTransactions() {
        return backend.supportsTransactions();
    }

    /**
     * Enlist 2..32 stores explicitly. The backend must bind the exact same database resource to all
     * views. No cross-resource two-phase commit or hidden independent writes.
     */
    public static <R> R groupTransaction(
        List<? extends DocumentStore> input,
        java.util.function.Function<StorageGroup, R> work
    ) {
        Objects.requireNonNull(work);
        var stores = enlisted(input);
        var backends = stores.stream().map(s -> s.backend).toList();
        if (!backends.getFirst().supportsGroup(backends)) {
            throw new StorageException(
                StorageException.Code.UNSUPPORTED,
                "Stores do not share a supported transactional resource"
            );
        }
        stores.forEach(s -> s.lifecycle.readLock().lock());
        try {
            for (var s : stores) {
                if (s.closed) {
                    throw new StorageException(
                        StorageException.Code.CLOSED,
                        "Enlisted store closed"
                    );
                }
            }
            return backends.getFirst()
                .group(
                    backends,
                    scoped -> {
                        if (scoped.size() != stores.size()) {
                            throw new StorageException(
                                StorageException.Code.CORRUPT_DATA,
                                "Invalid backend group views"
                            );
                        }
                        var views = new IdentityHashMap<DocumentStore, DocumentStore>();
                        try {
                            for (int i = 0; i < stores.size(); i++) {
                                var source = stores.get(i);
                                views.put(
                                    source,
                                    new RemoteDocumentStore(
                                        source.schema,
                                        source.limits,
                                        scoped.get(i),
                                        source.attempts
                                    )
                                );
                            }
                            return work.apply(new StorageGroup(views));
                        } finally {
                            views.values().forEach(DocumentStore::close);
                        }
                    }
                );
        } finally {
            stores.reversed().forEach(s -> s.lifecycle.readLock().unlock());
        }
    }

    public static boolean supportsGroupTransaction(List<? extends DocumentStore> input) {
        try {
            var backends = enlisted(input).stream().map(s -> s.backend).toList();
            return backends.getFirst().supportsGroup(backends);
        } catch (IllegalArgumentException | StorageException unsupported) {
            return false;
        }
    }

    private static List<RemoteDocumentStore> enlisted(List<? extends DocumentStore> input) {
        var values = List.copyOf(input);
        if (values.size() < 2 || values.size() > 32) {
            throw new IllegalArgumentException("Enlist 2..32 distinct collections");
        }
        var keys = new HashSet<me.blueslime.meteor.core.api.NamespacedKey>();
        var stores = new ArrayList<RemoteDocumentStore>();
        for (var value : values) {
            if (!(value instanceof RemoteDocumentStore store)
                || !keys.add(store.schema.collection())) {
                throw new IllegalArgumentException("Group requires distinct remote collections");
            }
            stores.add(store);
        }
        stores.sort(Comparator.comparing(s -> s.schema.collection().toString()));
        return stores;
    }

    @Override
    public <R> R inTransaction(java.util.function.Function<DocumentStore, R> work) {
        return operation(
            () -> {
                Objects.requireNonNull(work);
                if (!backend.supportsTransactions()) {
                    throw new StorageException(
                        StorageException.Code.UNSUPPORTED,
                        "No transaction capability"
                    );
                }
                return backend.transaction(
                    tx -> {
                        try (var view = new RemoteDocumentStore(schema, limits, tx, attempts)) {
                            return work.apply(view);
                        }
                    }
                );
            }
        );
    }

    public void close() {
        if (lifecycle.getReadHoldCount() > 0) {
            throw new IllegalStateException(
                "Cannot close store from its own operation/transaction"
            );
        }
        lifecycle.writeLock().lock();
        try {
            if (!closed) {
                backend.close();
                closed = true;
            }
        } finally {
            lifecycle.writeLock().unlock();
        }
    }
}
