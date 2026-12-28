package me.blueslime.meteor.storage.mongodb;

import com.mongodb.*;
import com.mongodb.client.*;
import com.mongodb.client.model.*;
import org.bson.Document;
import org.bson.conversions.Bson;
import me.blueslime.meteor.storage.api.*;
import me.blueslime.meteor.storage.runtime.*;
import me.blueslime.meteor.serialization.api.DataValue;
import java.util.*;
import java.util.function.Function;
import static com.mongodb.client.model.Filters.*;
import static com.mongodb.client.model.Updates.*;

/**
 * Native Mongo indexed documents with revision CAS. TRANSACTIONAL (replica set/sharded) commits
 * metadata and data together. STANDALONE uses a durable conservative slot reservation. An uncertain
 * write/crash can reserve an extra slot, never exceed capacity.
 */
public final class MongoStorage implements RemoteDocumentStore.Backend {
    public enum Mode {
        TRANSACTIONAL,
        STANDALONE
    }

    private static final String META = "__meteor_metadata__";
    private static final String UNIQUE_INDEX = "meteor_unique_v1";
    private static final Collation BINARY = Collation.builder().locale("simple").build();
    private final String fingerprint;
    private final NativeIndex.Layout layout;
    private final ClientSession boundSession;
    private final Thread boundOwner;
    private final ThreadLocal<Boolean> parentTransaction;
    private boolean boundActive = true;
    private final MongoClient client;
    private final boolean owned;
    private final MongoCollection<Document> collection;
    private final StorageSchema schema;
    private final StorageEncoding encoding;
    private final StorageLimits limits;
    private final Mode mode;

    private MongoStorage(
        MongoClient client,
        boolean owned,
        String db,
        StorageSchema schema,
        StorageLimits limits,
        Mode mode,
        ProjectionUpgrade upgrade
    ) {
        this.client = Objects.requireNonNull(client);
        this.owned = owned;
        boundSession = null;
        boundOwner = null;
        parentTransaction = new ThreadLocal<>();
        this.schema = Objects.requireNonNull(schema);
        this.limits = Objects.requireNonNull(limits);
        this.mode = Objects.requireNonNull(mode);
        encoding = new StorageEncoding(schema, limits);
        layout = new NativeIndex.Layout(schema);
        fingerprint = layout.fingerprint();
        collection = client.getDatabase(db)
            .getCollection("meteor_" + StorageEncoding.collectionKey(schema))
            .withReadPreference(ReadPreference.primary())
            .withReadConcern(
                mode == Mode.TRANSACTIONAL
                    ? ReadConcern.MAJORITY
                    : ReadConcern.LOCAL
            )
            .withWriteConcern(
                mode == Mode.TRANSACTIONAL
                    ? WriteConcern.MAJORITY
                    : WriteConcern.JOURNALED
            );
        try {
            if (collection.find(eq("_id", META)).first() == null
                && collection.find(ne("_id", META)).limit(1).first() != null) {
                throw new StorageException(
                    StorageException.Code.CORRUPT_DATA,
                    "Mongo metadata missing from nonempty collection"
                );
            }
            try {
                collection.updateOne(
                    eq("_id", META),
                    combine(
                        setOnInsert("collection", schema.collection().toString()),
                        setOnInsert("schema", schema.version()),
                        setOnInsert("clock", 0L),
                        setOnInsert("count", 0L),
                        setOnInsert("limit", limits.maxDocuments()),
                        setOnInsert("mode", mode.name()),
                        setOnInsert("projection", fingerprint)
                    ),
                    new UpdateOptions().upsert(true)
                );
            } catch (MongoWriteException ex) {
                if (ex.getError().getCode() != 11000) {
                    throw ex;
                }
            }
            verifyMeta(collection.find(eq("_id", META)).first());
            prepareProjection(Objects.requireNonNull(upgrade));
        } catch (MongoException e) {
            throw io("Initialize Mongo collection", e);
        }
    }

    private MongoStorage(MongoStorage parent, ClientSession session) {
        client = parent.client;
        owned = false;
        collection = parent.collection;
        schema = parent.schema;
        limits = parent.limits;
        mode = parent.mode;
        encoding = parent.encoding;
        layout = parent.layout;
        fingerprint = parent.fingerprint;
        parentTransaction = parent.parentTransaction;
        boundSession = session;
        boundOwner = Thread.currentThread();
    }

    private ClientSession session() {
        if (boundSession != null) {
            if (!boundActive || boundOwner != Thread.currentThread()) {
                throw new StorageException(
                    StorageException.Code.OWNERSHIP,
                    "Mongo transaction view cannot escape its owner thread or callback"
                );
            }
            return boundSession;
        }
        if (Boolean.TRUE.equals(parentTransaction.get())) {
            throw new StorageException(
                StorageException.Code.OWNERSHIP,
                "Use the supplied Mongo transaction view, not the parent store"
            );
        }
        return null;
    }

    public static DocumentStore open(
        MongoClient client,
        String database,
        StorageSchema schema,
        StorageLimits limits,
        Mode mode
    ) {
        return open(client, database, schema, limits, mode, ProjectionUpgrade.REQUIRE_CURRENT);
    }

    public static DocumentStore open(
        MongoClient client,
        String database,
        StorageSchema schema,
        StorageLimits limits,
        Mode mode,
        ProjectionUpgrade upgrade
    ) {
        return new RemoteDocumentStore(
            schema,
            limits,
            new MongoStorage(client, false, database, schema, limits, mode, upgrade)
        );
    }

    public static DocumentStore connect(
        String uri,
        String database,
        StorageSchema schema,
        StorageLimits limits,
        Mode mode
    ) {
        return connect(uri, database, schema, limits, mode, ProjectionUpgrade.REQUIRE_CURRENT);
    }

    public static DocumentStore connect(
        String uri,
        String database,
        StorageSchema schema,
        StorageLimits limits,
        Mode mode,
        ProjectionUpgrade upgrade
    ) {
        var client = MongoClients.create(uri);
        try {
            return new RemoteDocumentStore(
                schema,
                limits,
                new MongoStorage(client, true, database, schema, limits, mode, upgrade)
            );
        } catch (RuntimeException ex) {
            client.close();
            throw ex;
        }
    }

    private record Projection(
        Document scalar,
        List<String> unique,
        List<String> elements
    ) {}

    private Projection projection(DataValue.ObjectValue row) {
        var projected = new Document();
        layout.project(row)
            .forEach(
                (key, value) -> projected.append(
                    key,
                    new Document("r", value.rank())
                        .append("k", value.hexKey())
                        .append("t", value.originalText())
                        .append("f", value.foldedText())
                )
            );
        var unique = UniqueKeys.project(schema, row).stream().map(MongoStorage::referenceKey).toList();
        return new Projection(
            projected,
            unique,
            ElementKeys.project(schema, row).stream()
                .map(k -> k.fieldHash() + ":" + k.hex())
                .toList()
        );
    }

    private static String referenceKey(UniqueKeys.Key key) {
        return key.fieldHash() + ":" + key.hex();
    }

    private static boolean duplicate(MongoWriteException failure) {
        return failure.getError().getCode() == 11000;
    }

    private static boolean identityDuplicate(MongoWriteException failure) {
        var details = failure.getError().getDetails();
        var pattern = details == null ? null : details.get("keyPattern");
        return pattern != null && pattern.isDocument() && pattern.asDocument().containsKey("_id")
            || failure.getError().getMessage().contains("index: _id_ ");
    }

    private static StorageException duplicateConstraint(MongoWriteException failure) {
        return new StorageException(
            StorageException.Code.CONSTRAINT,
            "Unique secondary key or alias already claimed",
            failure
        );
    }

    @Override
    public Optional<StorageDocument> lookupUnique(UniqueKeys.Key key) {
        if (!UniqueKeys.enabled(schema)) {
            throw new StorageException(
                StorageException.Code.UNSUPPORTED,
                "No configured unique fields"
            );
        }
        var session = session();
        try {
            var filter = eq("u", referenceKey(key));
            var raw = (session == null ? collection.find(filter) : collection.find(session, filter))
                .collation(BINARY)
                .first();
            return raw == null ? Optional.empty() : Optional.of(decode(raw));
        } catch (MongoException ex) {
            throw io("Mongo unique lookup", ex);
        }
    }

    private void prepareProjection(ProjectionUpgrade upgrade) {
        var meta = collection.find(eq("_id", META)).first();
        String prior = meta.getString("projection");
        if (UniqueKeys.enabled(schema)) {
            collection.createIndex(
                new Document("u", 1),
                new IndexOptions()
                    .name(UNIQUE_INDEX)
                    .unique(true)
                    .sparse(true)
                    .collation(BINARY)
            );
        }
        if (ElementKeys.enabled(schema)) {
            collection.createIndex(
                new Document("a", 1),
                new IndexOptions().name("meteor_elements_v1").sparse(true).collation(BINARY)
            );
        }
        if (!fingerprint.equals(prior) || upgrade == ProjectionUpgrade.REBUILD_OFFLINE) {
            long count = collection.countDocuments(ne("_id", META));
            if (count != 0 && upgrade != ProjectionUpgrade.REBUILD_OFFLINE) {
                throw new StorageException(
                    StorageException.Code.UNSUPPORTED,
                    "Mongo native index layout differs; back up, stop all writers and reopen with REBUILD_OFFLINE"
                );
            }
            // Rebuild is explicitly offline, repeatable. Marker blocks normal open during partial
            // rebuild.
            collection.updateOne(eq("_id", META), set("projection", "rebuilding"));
            collection.updateMany(ne("_id", META), combine(unset("u"), unset("a")));
            try (var cursor = collection.find(ne("_id", META)).batchSize(128).iterator()) {
                while (cursor.hasNext()) {
                    var row = cursor.next();
                    var data = decode(row);
                    String hash = encoding.key(data.id());
                    var projection = projection(data.data());
                    var update = combine(
                        set("q", projection.scalar()),
                        projection.unique().isEmpty()
                            ? unset("u")
                            : set("u", projection.unique()),
                        projection.elements().isEmpty()
                            ? unset("a")
                            : set("a", projection.elements())
                    );
                    if (collection
                        .updateOne(
                            and(eq("_id", hash), eq("revision", data.revision())),
                            update
                        )
                        .getMatchedCount() != 1) {
                        throw new StorageException(
                            StorageException.Code.OWNERSHIP,
                            "Mongo projection rebuild requires stopped writers"
                        );
                    }
                }
            }
            collection.updateOne(eq("_id", META), set("projection", fingerprint));
        }
        if (collection.find(and(ne("_id", META), exists("q", false))).limit(1).first() != null) {
            throw new StorageException(
                StorageException.Code.CORRUPT_DATA,
                "Missing Mongo projection: stop mixed-version writers, verify backup and rebuild offline"
            );
        }
        // One bounded scalar compound index per declared field. Mongo uses simple/binary collation.
        var wanted = new HashSet<String>();
        for (var hash : NativeIndex.scalarHashes(schema)) {
            String path = "q." + hash, name = "meteor_q_" + hash;
            wanted.add(name);
            // Index key direction ASC. Reverse scans are supported natively.
            var keys = new Document(path + ".r", 1).append(path + ".k", 1);
            String idPath = MongoIndexQuery.field("_id");
            keys.putIfAbsent(idPath + ".r", 1);
            keys.putIfAbsent(idPath + ".k", 1);
            collection.createIndex(keys, new IndexOptions().name(name).collation(BINARY));
        }
        if (upgrade == ProjectionUpgrade.REBUILD_OFFLINE) {
            for (var index : collection.listIndexes()) {
                String name = index.getString("name");
                if (name != null
                    && name.matches("meteor_q_[a-f0-9]{64}")
                    && !wanted.contains(name)) {
                    collection.dropIndex(name);
                }
            }
        }
    }

    @Override
    public boolean supportsCount(StoragePredicate predicate) {
        return NativeIndex.countSupported(schema, predicate)
            && MongoIndexQuery.textSupported(predicate);
    }

    @Override
    public boolean supportsQuery(StorageQuery query) {
        return NativeIndex.querySupported(schema, query)
            && MongoIndexQuery.textSupported(query.filter());
    }

    @Override
    public OptionalLong count(StoragePredicate predicate) {
        if (!supportsCount(predicate)) {
            return OptionalLong.empty();
        }
        try {
            var session = session();
            var filter = and(ne("_id", META), MongoIndexQuery.where(predicate));
            var options = new CountOptions().collation(BINARY);
            return OptionalLong.of(
                session == null
                    ? collection.countDocuments(filter, options)
                    : collection.countDocuments(session, filter, options)
            );
        } catch (MongoException e) {
            throw io("Native Mongo count", e);
        }
    }

    @Override
    public Optional<StoragePage<StorageDocument>> query(StorageQuery query) {
        if (!supportsQuery(query)) {
            return Optional.empty();
        }
        var rows = new ArrayList<StorageDocument>();
        long bytes = 0;
        boolean more = false;
        var session = session();
        var filter = and(ne("_id", META), MongoIndexQuery.where(query.filter()));
        try (var cursor = (session == null ? collection.find(filter) : collection.find(session, filter))
            .collation(BINARY)
            .sort(MongoIndexQuery.sort(query))
            .skip(query.offset())
            .limit(Math.addExact(query.limit(), 1))
            .iterator()) {
            while (cursor.hasNext()) {
                var raw = cursor.next();
                if (rows.size() == query.limit()) {
                    more = true;
                    break;
                }
                bytes = StorageEncoding.addScanBytes(bytes, raw.getString("payload"));
                rows.add(decode(raw));
            }
            return Optional.of(
                new StoragePage<>(
                    rows,
                    more
                        ? OptionalInt.of(Math.addExact(query.offset(), query.limit()))
                        : OptionalInt.empty()
                )
            );
        } catch (MongoException e) {
            throw io("Native Mongo query", e);
        }
    }

    private void verifyMeta(Document meta) {
        if (meta == null
            || !schema.collection().toString().equals(meta.getString("collection"))
            || !Integer.valueOf(schema.version()).equals(meta.getInteger("schema"))
            || !Integer.valueOf(limits.maxDocuments()).equals(meta.getInteger("limit"))
            || !mode.name().equals(meta.getString("mode"))
            || number(meta, "clock") < 0
            || number(meta, "count") < 0
            || number(meta, "count") > limits.maxDocuments()) {
            throw new StorageException(
                StorageException.Code.CORRUPT_DATA,
                "Mongo collection, schema, mode or capacity mismatch"
            );
        }
    }

    private static long number(Document d, String key) {
        Object n = d.get(key);
        if (!(n instanceof Long || n instanceof Integer)) {
            throw new StorageException(
                StorageException.Code.CORRUPT_DATA,
                "Invalid Mongo metadata number " + key
            );
        }
        return ((Number) n).longValue();
    }

    private StorageDocument decode(Document doc) {
        return encoding.decode(
            doc.getString("_id"),
            number(doc, "revision"),
            doc.getString("payload")
        );
    }

    private StorageDocument read(ClientSession session, String hash, StorageId id) {
        var raw = session == null
            ? collection.find(eq("_id", hash)).first()
            : collection.find(session, eq("_id", hash)).first();
        if (raw == null) {
            return null;
        }
        var d = decode(raw);
        if (!d.id().equals(id)) {
            throw new StorageException(
                StorageException.Code.CORRUPT_DATA,
                "Mongo identity collision"
            );
        }
        return d;
    }

    public Optional<StorageDocument> read(StorageId id) {
        try {
            return Optional.ofNullable(read(session(), encoding.key(id), id));
        } catch (MongoException e) {
            throw io("Read Mongo record", e);
        }
    }

    public OptionalLong countAll() {
        try {
            var session = session();
            return OptionalLong.of(
                session == null
                    ? collection.countDocuments(ne("_id", META))
                    : collection.countDocuments(session, ne("_id", META))
            );
        } catch (MongoException e) {
            throw io("Count Mongo collection", e);
        }
    }

    public List<StorageDocument> scan(int max) {
        var session = session();
        try (var cursor = (session == null
            ? collection.find(ne("_id", META))
            : collection.find(session, ne("_id", META)))
            .limit(max == Integer.MAX_VALUE ? max : max + 1)
            .iterator()) {
            var docs = new ArrayList<StorageDocument>();
            long bytes = 0;
            while (cursor.hasNext()) {
                if (docs.size() >= max) {
                    throw new StorageException(StorageException.Code.CAPACITY, "Mongo scan limit");
                }
                var doc = cursor.next();
                bytes = StorageEncoding.addScanBytes(bytes, doc.getString("payload"));
                docs.add(decode(doc));
            }
            return List.copyOf(docs);
        } catch (MongoException e) {
            throw io("Scan Mongo collection", e);
        }
    }

    @Override
    public boolean supportsAtomicBatch() {
        return mode == Mode.TRANSACTIONAL;
    }

    @Override
    public StorageBatch.Result batch(StorageBatch batch, int max) {
        if (!supportsAtomicBatch()) {
            throw new StorageException(
                StorageException.Code.UNSUPPORTED,
                "Mongo atomic bulk requires replica-set/sharded transactional mode"
            );
        }
        var payloads = new HashMap<StorageId, String>();
        var projections = new HashMap<StorageId, Projection>();
        long bytes = 0;
        for (var edit : batch.edits()) {
            DataValue.ObjectValue value = switch (edit) {
            case StorageBatch.Insert insert -> insert.value();
            case StorageBatch.Replace replace -> replace.value();
            case StorageBatch.Delete ignored -> null;
            };
            if (value != null) {
                String payload = encoding.encode(value);
                bytes += StorageEncoding.bytes(payload);
                if (bytes > BatchSupport.MAX_PAYLOAD_BYTES) {
                    throw new StorageException(
                        StorageException.Code.CAPACITY,
                        "Atomic bulk payload budget"
                    );
                }
                payloads.put(edit.id(), payload);
                projections.put(edit.id(), projection(value));
            }
        }
        try {
            var current = session();
            if (current != null) {
                return batchOn(current, batch, max, payloads, projections);
            }
            try (var session = client.startSession()) {
                return session.withTransaction(
                    () -> batchOn(session, batch, max, payloads, projections),
                    TransactionOptions.builder()
                        .readConcern(ReadConcern.SNAPSHOT)
                        .writeConcern(WriteConcern.MAJORITY)
                        .build()
                );
            }
        } catch (MongoBulkWriteException ex) {
            if (ex.getWriteErrors().stream().anyMatch(e -> e.getCode() == 11000)) {
                throw new StorageException(
                    StorageException.Code.CONSTRAINT,
                    "Mongo bulk unique key collision",
                    ex
                );
            }
            throw io("Mongo bulk failed", ex);
        } catch (MongoException failure) {
            if (failure.hasErrorLabel(MongoException.UNKNOWN_TRANSACTION_COMMIT_RESULT_LABEL)) {
                throw new StorageException(
                    StorageException.Code.COMMIT_UNKNOWN,
                    "Mongo bulk commit could not be confirmed",
                    failure
                );
            }
            throw io("Mongo bulk failed", failure);
        }
    }

    private StorageBatch.Result batchOn(
        ClientSession session,
        StorageBatch batch,
        int max,
        Map<StorageId, String> payloads,
        Map<StorageId, Projection> projections
    ) {
        var meta = collection.find(session, eq("_id", META)).first();
        verifyMeta(meta);
        if (max != limits.maxDocuments() || !fingerprint.equals(meta.getString("projection"))) {
            throw new StorageException(
                StorageException.Code.OWNERSHIP,
                "Mongo batch layout changed"
            );
        }
        long clock = number(meta, "clock"), count = number(meta, "count");
        var prior = new HashMap<StorageId, StorageDocument>();
        var hashes = batch.edits().stream().map(e -> encoding.key(e.id())).toList();
        long previousBytes = 0;
        try (var cursor = collection.find(session, in("_id", hashes)).iterator()) {
            while (cursor.hasNext()) {
                var row = cursor.next();
                previousBytes = StorageEncoding.addScanBytes(previousBytes, row.getString("payload"));
                var document = decode(row);
                prior.put(document.id(), document);
            }
        }
        var plan = BatchSupport.plan(batch, prior, clock, count, max);
        if (!plan.result().committed() || plan.changes().isEmpty()) {
            return plan.result();
        }
        // Metadata makes all compliant mutations serialize at commit. Driver retries a replayable
        // internal batch on a transient transaction conflict (never a user callback).
        var locked = collection.updateOne(
            session,
            and(
                eq("_id", META),
                eq("clock", clock),
                eq("count", count),
                eq("projection", fingerprint)
            ),
            combine(set("clock", plan.clock()), set("count", plan.count()))
        );
        if (locked.getModifiedCount() != 1) {
            throw new StorageException(
                StorageException.Code.CORRUPT_DATA,
                "Mongo bulk metadata changed"
            );
        }
        if (UniqueKeys.enabled(schema)) {
            var existing = plan.changes().stream()
                .filter(c -> c.old() != null)
                .map(c -> encoding.key(c.id()))
                .toList();
            if (!existing.isEmpty()) {
                collection.updateMany(session, in("_id", existing), unset("u"));
            }
        }
        var models = new ArrayList<WriteModel<Document>>();
        int inserts = 0, replaces = 0, deletes = 0;
        for (var change : plan.changes()) {
            String hash = encoding.key(change.id());
            if (change.next() == null) {
                models.add(
                    new DeleteOneModel<>(
                        and(eq("_id", hash), eq("revision", change.old().revision()))
                    )
                );
                deletes++;
            } else {
                var row = raw(
                    hash,
                    change.revision(),
                    payloads.get(change.id()),
                    projections.get(change.id())
                );
                if (change.old() == null) {
                    models.add(new InsertOneModel<>(row));
                    inserts++;
                } else {
                    models.add(
                        new ReplaceOneModel<>(
                            and(eq("_id", hash), eq("revision", change.old().revision())),
                            row
                        )
                    );
                    replaces++;
                }
            }
        }
        var result = collection.bulkWrite(session, models, new BulkWriteOptions().ordered(true));
        if (result.getInsertedCount() != inserts
            || result.getMatchedCount() != replaces
            || result.getModifiedCount() != replaces
            || result.getDeletedCount() != deletes) {
            throw new StorageException(
                StorageException.Code.CORRUPT_DATA,
                "Mongo bulk affected-row mismatch"
            );
        }
        return plan.result();
    }

    public long write(StorageId id, long expected, DataValue.ObjectValue value, int max) {
        if (max != limits.maxDocuments()) {
            throw new StorageException(
                StorageException.Code.CORRUPT_DATA,
                "Mongo capacity mismatch"
            );
        }
        String hash = encoding.key(id), payload = value == null ? null : encoding.encode(value);
        Projection projected = value == null ? null : projection(value);
        try {
            var current = session();
            if (current != null) {
                return transactional(current, id, hash, expected, payload, projected);
            }
            if (mode == Mode.TRANSACTIONAL) {
                try (var session = client.startSession()) {
                    try {
                        return session.withTransaction(
                            () -> transactional(
                                session,
                                id,
                                hash,
                                expected,
                                payload,
                                projected
                            ),
                            TransactionOptions.builder()
                                .readConcern(ReadConcern.SNAPSHOT)
                                .writeConcern(WriteConcern.MAJORITY)
                                .build()
                        );
                    } catch (MongoWriteException ex) {
                        if (duplicate(ex)) {
                            if (identityDuplicate(ex)) {
                                return 0;
                            }
                            throw duplicateConstraint(ex);
                        }
                        throw ex;
                    }
                }
            }
            return standalone(id, hash, expected, payload, projected);
        } catch (MongoWriteException conflict) {
            if (duplicate(conflict)) {
                throw duplicateConstraint(conflict);
            }
            throw io("Mongo mutation failed", conflict);
        } catch (MongoException e) {
            if (e.hasErrorLabel(MongoException.UNKNOWN_TRANSACTION_COMMIT_RESULT_LABEL)
                || boundSession == null
                    && (e instanceof MongoSocketException
                        || e instanceof MongoTimeoutException)) {
                throw new StorageException(
                    StorageException.Code.COMMIT_UNKNOWN,
                    "Mongo write outcome could not be confirmed; reconcile before retry",
                    e
                );
            }
            throw io("Mongo mutation failed", e);
        }
    }

    private long reserve(ClientSession session, boolean inserted) {
        Bson filter = and(
            eq("_id", META),
            lt("clock", Long.MAX_VALUE),
            eq("limit", limits.maxDocuments()),
            eq("projection", fingerprint),
            gte("count", 0L),
            inserted
                ? lt("count", limits.maxDocuments())
                : lte("count", limits.maxDocuments())
        );
        Bson update = inserted ? combine(inc("clock", 1L), inc("count", 1L)) : inc("clock", 1L);
        var options = new FindOneAndUpdateOptions().returnDocument(ReturnDocument.AFTER);
        var meta = session == null
            ? collection.findOneAndUpdate(filter, update, options)
            : collection.findOneAndUpdate(session, filter, update, options);
        if (meta == null) {
            var current = session == null
                ? collection.find(eq("_id", META)).first()
                : collection.find(session, eq("_id", META)).first();
            verifyMeta(current);
            if (!fingerprint.equals(current.getString("projection"))) {
                throw new StorageException(
                    StorageException.Code.OWNERSHIP,
                    "Mongo projection changed; reopen with current schema"
                );
            }
            throw new StorageException(
                StorageException.Code.CAPACITY,
                "Mongo collection full or revision exhausted"
            );
        }
        verifyMeta(meta);
        return number(meta, "clock");
    }

    private void releaseSlot(ClientSession session) {
        var result = session == null
            ? collection.updateOne(
                and(eq("_id", META), gt("count", 0L)),
                inc("count", -1L)
            )
            : collection.updateOne(
                session,
                and(eq("_id", META), gt("count", 0L)),
                inc("count", -1L)
            );
        if (result.getModifiedCount() != 1) {
            throw new StorageException(
                StorageException.Code.CORRUPT_DATA,
                "Mongo slot accounting mismatch"
            );
        }
    }

    private Document raw(String hash, long revision, String payload, Projection projected) {
        var row = new Document("_id", hash)
            .append("revision", revision)
            .append("payload", payload)
            .append("q", projected.scalar());
        if (!projected.unique().isEmpty()) {
            row.append("u", projected.unique());
        }
        if (!projected.elements().isEmpty()) {
            row.append("a", projected.elements());
        }
        return row;
    }

    private long transactional(
        ClientSession session,
        StorageId id,
        String hash,
        long expected,
        String payload,
        Projection projected
    ) {
        var old = read(session, hash, id);
        if ((old == null ? 0 : old.revision()) != expected) {
            return 0;
        }
        boolean inserting = old == null;
        long revision = reserve(session, inserting);
        var filter = and(eq("_id", hash), eq("revision", expected));
        if (inserting) {
            if (payload == null) {
                throw new IllegalArgumentException("Delete absent");
            }
            collection.insertOne(session, raw(hash, revision, payload, projected));
        } else if (payload == null) {
            if (collection.deleteOne(session, filter).getDeletedCount() != 1) {
                throw new StorageException(
                    StorageException.Code.CORRUPT_DATA,
                    "Mongo transaction lost record"
                );
            }
            releaseSlot(session);
        } else if (collection
            .replaceOne(session, filter, raw(hash, revision, payload, projected))
            .getModifiedCount() != 1) {
            throw new StorageException(
                StorageException.Code.CORRUPT_DATA,
                "Mongo transaction lost record"
            );
        }
        return revision;
    }

    private long standalone(
        StorageId id,
        String hash,
        long expected,
        String payload,
        Projection projected
    ) {
        var old = read(null, hash, id);
        if ((old == null ? 0 : old.revision()) != expected) {
            return 0;
        }
        boolean inserting = old == null;
        long revision = reserve(null, inserting);
        var filter = and(eq("_id", hash), eq("revision", expected));
        if (inserting) {
            if (payload == null) {
                releaseSlot(null);
                throw new IllegalArgumentException("Delete absent");
            }
            try {
                collection.insertOne(raw(hash, revision, payload, projected));
                return revision;
            } catch (MongoWriteException e) {
                if (duplicate(e)) {
                    releaseSlot(null);
                    if (identityDuplicate(e)) {
                        return 0;
                    }
                    throw duplicateConstraint(e);
                }
                throw e;
            }
        }
        if (payload == null) {
            if (collection.deleteOne(filter).getDeletedCount() == 0) {
                return 0;
            }
            releaseSlot(null);
            return revision;
        }
        return collection
            .replaceOne(filter, raw(hash, revision, payload, projected))
            .getModifiedCount() == 1
                ? revision
                : 0;
    }

    private static StorageException io(String message, MongoException e) {
        return new StorageException(StorageException.Code.IO, message, e);
    }

    @Override
    public boolean supportsTransactions() {
        return mode == Mode.TRANSACTIONAL && boundSession == null;
    }

    @Override
    public <R> R transaction(Function<RemoteDocumentStore.Backend, R> work) {
        Objects.requireNonNull(work);
        if (!supportsTransactions()) {
            throw new StorageException(
                StorageException.Code.UNSUPPORTED,
                "Mongo application transactions require replica set/sharded transactional mode"
            );
        }
        session(); // reject parent calls from inside another active callback
        try (var session = client.startSession()) {
            session.startTransaction(
                TransactionOptions.builder()
                    .readConcern(ReadConcern.SNAPSHOT)
                    .writeConcern(WriteConcern.MAJORITY)
                    .build()
            );
            var scoped = new MongoStorage(this, session);
            parentTransaction.set(true);
            boolean attemptedCommit = false;
            try {
                R result = work.apply(scoped);
                attemptedCommit = true;
                try {
                    session.commitTransaction();
                } catch (MongoException failure) {
                    throw new StorageException(
                        StorageException.Code.COMMIT_UNKNOWN,
                        "Mongo transaction commit could not be confirmed; reconcile before retry",
                        failure
                    );
                }
                return result;
            } catch (RuntimeException | Error failure) {
                // Do not automatically re-run an application callback or claim abort after an
                // uncertain commit.
                if (!attemptedCommit) {
                    try {
                        if (session.hasActiveTransaction()) {
                            session.abortTransaction();
                        }
                    } catch (MongoException abort) {
                        failure.addSuppressed(abort);
                    }
                }
                throw failure;
            } finally {
                scoped.boundActive = false;
                parentTransaction.remove();
            }
        }
    }

    @Override
    public boolean supportsGroup(List<RemoteDocumentStore.Backend> backends) {
        return supportsTransactions()
            && backends.size() >= 2
            && backends.stream()
                .allMatch(
                    b -> b instanceof MongoStorage m
                        && m.client == client
                        && m.supportsTransactions()
                );
    }

    @Override
    public <R> R group(
        List<RemoteDocumentStore.Backend> backends,
        Function<List<RemoteDocumentStore.Backend>, R> work
    ) {
        if (!supportsGroup(backends)) {
            throw new StorageException(
                StorageException.Code.UNSUPPORTED,
                "Group requires same exact MongoClient and transactional mode"
            );
        }
        var parents = backends.stream().map(MongoStorage.class::cast).toList();
        parents.forEach(MongoStorage::session);
        try (var session = client.startSession()) {
            session.startTransaction(
                TransactionOptions.builder()
                    .readConcern(ReadConcern.SNAPSHOT)
                    .writeConcern(WriteConcern.MAJORITY)
                    .build()
            );
            var scoped = new ArrayList<MongoStorage>();
            boolean attemptedCommit = false;
            try {
                for (var p : parents) {
                    p.parentTransaction.set(true);
                    scoped.add(new MongoStorage(p, session));
                }
                R result = work.apply(new ArrayList<RemoteDocumentStore.Backend>(scoped));
                attemptedCommit = true;
                try {
                    session.commitTransaction();
                } catch (MongoException ex) {
                    throw new StorageException(
                        StorageException.Code.COMMIT_UNKNOWN,
                        "Mongo group commit could not be confirmed",
                        ex
                    );
                }
                return result;
            } catch (RuntimeException | Error failure) {
                if (!attemptedCommit) {
                    try {
                        if (session.hasActiveTransaction()) {
                            session.abortTransaction();
                        }
                    } catch (MongoException abort) {
                        failure.addSuppressed(abort);
                    }
                }
                throw failure;
            } finally {
                scoped.forEach(v -> v.boundActive = false);
                parents.forEach(p -> p.parentTransaction.remove());
            }
        }
    }

    public void close() {
        if (boundSession != null) {
            boundActive = false;
            return;
        }
        if (owned) {
            client.close();
        }
    }
}
