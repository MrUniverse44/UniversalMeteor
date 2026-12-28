package me.blueslime.meteor.storage.sql;

import com.zaxxer.hikari.*;
import me.blueslime.meteor.storage.api.*;
import me.blueslime.meteor.storage.runtime.*;
import me.blueslime.meteor.serialization.api.DataValue;
import javax.sql.DataSource;
import java.sql.*;
import java.time.Duration;
import java.util.*;
import java.util.function.Function;

/**
 * Native indexed records and exact scalar projection. Mutations publish payload+projection in one
 * JDBC transaction, including metadata. Explicit application transactions are single collection.
 */
public final class JdbcDocumentStore implements RemoteDocumentStore.Backend {
    private final DataSource source;
    private final AutoCloseable owned;
    private final StorageEncoding encoding;
    private final String meta, docs, fields, indexMeta, unique, elements;
    private final StorageSchema schema;
    private final SqlDialect dialect;
    private final StorageLimits limits;
    private final NativeIndex.Layout layout;
    private final ThreadLocal<Boolean> parentTransaction;
    private final Connection transactionConnection;
    private final Thread transactionOwner;
    private boolean transactionActive = true;

    private JdbcDocumentStore(
        DataSource source,
        AutoCloseable owned,
        SqlDialect dialect,
        StorageSchema schema,
        StorageLimits limits,
        ProjectionUpgrade upgrade
    ) {
        this.source = Objects.requireNonNull(source);
        this.owned = owned;
        this.dialect = Objects.requireNonNull(dialect);
        this.schema = Objects.requireNonNull(schema);
        this.limits = Objects.requireNonNull(limits);
        encoding = new StorageEncoding(schema, limits);
        layout = new NativeIndex.Layout(schema);
        parentTransaction = new ThreadLocal<>();
        transactionConnection = null;
        transactionOwner = null;
        String key = "meteor_" + StorageEncoding.collectionKey(schema).substring(0, 40);
        meta = key + "_meta";
        docs = key + "_docs";
        fields = key + "_fields";
        indexMeta = key + "_idxmeta";
        unique = key + "_unique";
        elements = key + "_elements";
        String binary = switch (dialect) {
        case SQLITE -> "BLOB";
        case POSTGRESQL -> "BYTEA";
        case MARIADB, MYSQL -> "VARBINARY(" + NativeIndex.MAX_KEY_BYTES + ")";
        };
        try (Connection c = source.getConnection();
            Statement s = c.createStatement()) {
            if (!c.getAutoCommit()) {
                c.setAutoCommit(true);
            }
            s.executeUpdate(
                "CREATE TABLE IF NOT EXISTS "
                    + meta
                    + " (slot INTEGER PRIMARY KEY, collection_name VARCHAR(1024) NOT NULL, schema_version INTEGER NOT NULL, clock BIGINT NOT NULL, doc_count BIGINT NOT NULL, doc_limit INTEGER NOT NULL)"
                    + dialect.tableSuffix()
            );
            s.executeUpdate(
                "CREATE TABLE IF NOT EXISTS "
                    + docs
                    + " (id_hash CHAR(64) PRIMARY KEY, revision BIGINT NOT NULL, payload "
                    + dialect.payloadType()
                    + " NOT NULL)"
                    + dialect.tableSuffix()
            );
            try (var ps = c.prepareStatement(dialect.createMetadata(meta))) {
                ps.setString(1, schema.collection().toString());
                ps.setInt(2, schema.version());
                ps.setInt(3, limits.maxDocuments());
                ps.executeUpdate();
            }
            try (var rs = s.executeQuery(
                "SELECT collection_name,schema_version,clock,doc_count,doc_limit FROM "
                    + meta
                    + " WHERE slot=1"
            )) {
                if (!rs.next()
                    || !schema.collection().toString().equals(rs.getString(1))
                    || schema.version() != rs.getInt(2)
                    || rs.getLong(3) < 0
                    || rs.getLong(4) < 0
                    || rs.getLong(4) > limits.maxDocuments()
                    || rs.getInt(5) != limits.maxDocuments()) {
                    throw new StorageException(
                        StorageException.Code.CORRUPT_DATA,
                        "JDBC collection/schema/capacity mismatch"
                    );
                }
            }
            s.executeUpdate(
                "CREATE TABLE IF NOT EXISTS "
                    + fields
                    + " (id_hash CHAR(64) NOT NULL, field_hash CHAR(64) NOT NULL, value_rank INTEGER NOT NULL, sort_key "
                    + binary
                    + " NOT NULL, text_raw "
                    + binary
                    + " NOT NULL, text_fold "
                    + binary
                    + " NOT NULL, PRIMARY KEY(id_hash,field_hash))"
                    + dialect.tableSuffix()
            );
            s.executeUpdate(
                "CREATE TABLE IF NOT EXISTS "
                    + indexMeta
                    + " (slot INTEGER PRIMARY KEY, fingerprint CHAR(64) NOT NULL)"
                    + dialect.tableSuffix()
            );
            if (UniqueKeys.enabled(schema)) {
                String keyType = switch (dialect) {
                case SQLITE -> "BLOB";
                case POSTGRESQL -> "BYTEA";
                case MARIADB, MYSQL -> "VARBINARY(" + UniqueKeys.MAX_KEY_BYTES + ")";
                };
                s.executeUpdate(
                    "CREATE TABLE IF NOT EXISTS "
                        + unique
                        + " (field_hash CHAR(64) NOT NULL, key_bytes "
                        + keyType
                        + " NOT NULL, id_hash CHAR(64) NOT NULL, PRIMARY KEY(field_hash,key_bytes))"
                        + dialect.tableSuffix()
                );
                if (dialect.mysqlFamily()) {
                    try (var p = c.prepareStatement(
                        "SELECT ENGINE FROM information_schema.TABLES WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME=?"
                    )) {
                        p.setString(1, unique);
                        try (var rs = p.executeQuery()) {
                            if (!rs.next() || !"InnoDB".equalsIgnoreCase(rs.getString(1))) {
                                throw new StorageException(
                                    StorageException.Code.UNSUPPORTED,
                                    "Transactional unique index table required"
                                );
                            }
                        }
                    }
                }
            }
            if (ElementKeys.enabled(schema)) {
                String keyType = switch (dialect) {
                case SQLITE -> "BLOB";
                case POSTGRESQL -> "BYTEA";
                case MARIADB, MYSQL -> "VARBINARY(" + UniqueKeys.MAX_KEY_BYTES + ")";
                };
                s.executeUpdate(
                    "CREATE TABLE IF NOT EXISTS "
                        + elements
                        + " (field_hash CHAR(64) NOT NULL, key_bytes "
                        + keyType
                        + " NOT NULL, id_hash CHAR(64) NOT NULL, PRIMARY KEY(field_hash,key_bytes,id_hash))"
                        + dialect.tableSuffix()
                );
                if (dialect.mysqlFamily()) {
                    try (var p = c.prepareStatement(
                        "SELECT ENGINE FROM information_schema.TABLES WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME=?"
                    )) {
                        p.setString(1, elements);
                        try (var rs = p.executeQuery()) {
                            if (!rs.next() || !"InnoDB".equalsIgnoreCase(rs.getString(1))) {
                                throw new StorageException(
                                    StorageException.Code.UNSUPPORTED,
                                    "Transactional array index table required"
                                );
                            }
                        }
                    }
                }
            }
            createIndex(c, key + "_fkey", "field_hash,value_rank,sort_key,id_hash");
            createIndex(c, key + "_ftext", "field_hash,value_rank,text_fold,id_hash");
            if (dialect.mysqlFamily()) {
                try (var ps = c.prepareStatement(
                    "SELECT ENGINE FROM information_schema.TABLES WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME IN (?,?,?,?)"
                )) {
                    ps.setString(1, meta);
                    ps.setString(2, docs);
                    ps.setString(3, fields);
                    ps.setString(4, indexMeta);
                    try (var rs = ps.executeQuery()) {
                        int count = 0;
                        while (rs.next()) {
                            if (!"InnoDB".equalsIgnoreCase(rs.getString(1))) {
                                throw new StorageException(
                                    StorageException.Code.UNSUPPORTED,
                                    "Transactional InnoDB tables required"
                                );
                            }
                            count++;
                        }
                        if (count != 4) {
                            throw new StorageException(
                                StorageException.Code.CORRUPT_DATA,
                                "Missing SQL tables"
                            );
                        }
                    }
                }
            }
            prepareProjection(c, Objects.requireNonNull(upgrade));
        } catch (SQLException e) {
            throw fail("Initialize SQL collection", e);
        }
    }

    private JdbcDocumentStore(JdbcDocumentStore parent, Connection connection) {
        source = parent.source;
        owned = null;
        dialect = parent.dialect;
        schema = parent.schema;
        limits = parent.limits;
        encoding = parent.encoding;
        layout = parent.layout;
        meta = parent.meta;
        docs = parent.docs;
        fields = parent.fields;
        indexMeta = parent.indexMeta;
        unique = parent.unique;
        elements = parent.elements;
        parentTransaction = parent.parentTransaction;
        transactionConnection = connection;
        transactionOwner = Thread.currentThread();
    }

    private void createIndex(Connection connection, String name, String columns)
        throws SQLException {
        if (!dialect.mysqlFamily()) {
            try (var s = connection.createStatement()) {
                s.executeUpdate(
                    "CREATE INDEX IF NOT EXISTS "
                        + name
                        + " ON "
                        + fields
                        + " ("
                        + columns
                        + ")"
                );
            }
            return;
        }
        if (hasIndex(connection, name)) {
            return;
        }
        try (var s = connection.createStatement()) {
            s.executeUpdate("CREATE INDEX " + name + " ON " + fields + " (" + columns + ")");
        } catch (SQLException collision) {
            if (!hasIndex(connection, name)) {
                throw collision;
            }
        }
    }

    private boolean hasIndex(Connection c, String name) throws SQLException {
        try (var rs = c.getMetaData().getIndexInfo(c.getCatalog(), null, fields, false, false)) {
            while (rs.next()) {
                if (name.equalsIgnoreCase(rs.getString("INDEX_NAME"))) {
                    return true;
                }
            }
            return false;
        }
    }

    private void prepareProjection(Connection c, ProjectionUpgrade upgrade) throws SQLException {
        String fingerprint = layout.fingerprint();
        c.setAutoCommit(false);
        try {
            // Serialize projection initialization/rebuild against all current-format writers.
            try (var s = c.createStatement()) {
                s.executeUpdate("UPDATE " + meta + " SET clock=clock WHERE slot=1");
            }
            String prior = null;
            try (var s = c.createStatement();
                var rs = s.executeQuery(
                    "SELECT fingerprint FROM " + indexMeta + " WHERE slot=1"
                )) {
                if (rs.next()) {
                    prior = rs.getString(1);
                }
            }
            if (!fingerprint.equals(prior) || upgrade == ProjectionUpgrade.REBUILD_OFFLINE) {
                long n;
                try (var s = c.createStatement();
                    var rs = s.executeQuery("SELECT COUNT(*) FROM " + docs)) {
                    if (!rs.next()) {
                        throw new StorageException(
                            StorageException.Code.CORRUPT_DATA,
                            "Missing row count"
                        );
                    }
                    n = rs.getLong(1);
                }
                if (n != 0 && upgrade != ProjectionUpgrade.REBUILD_OFFLINE) {
                    throw new StorageException(
                        StorageException.Code.UNSUPPORTED,
                        "Native index layout differs; stop all writers, back up collection and reopen with REBUILD_OFFLINE"
                    );
                }
                try (var s = c.createStatement()) {
                    s.executeUpdate("DELETE FROM " + fields);
                    s.executeUpdate("DELETE FROM " + indexMeta);
                    if (UniqueKeys.enabled(schema)) {
                        s.executeUpdate("DELETE FROM " + unique);
                    }
                    if (ElementKeys.enabled(schema)) {
                        s.executeUpdate("DELETE FROM " + elements);
                    }
                }
                String last = "";
                for (;;) {
                    var page = new ArrayList<StorageDocument>();
                    try (var p = c.prepareStatement(
                        "SELECT id_hash,revision,payload FROM "
                            + docs
                            + " WHERE id_hash>? ORDER BY id_hash LIMIT 128"
                    )) {
                        p.setString(1, last);
                        try (var rs = p.executeQuery()) {
                            while (rs.next()) {
                                last = rs.getString(1);
                                page.add(encoding.decode(last, rs.getLong(2), rs.getString(3)));
                            }
                        }
                    }
                    for (var doc : page) {
                        var hash = encoding.key(doc.id());
                        insertProjection(c, hash, layout.project(doc.data()));
                        changeUnique(c, hash, Set.of(), UniqueKeys.project(schema, doc.data()));
                        changeElements(c, hash, Set.of(), ElementKeys.project(schema, doc.data()));
                    }
                    if (page.size() < 128) {
                        break;
                    }
                }
                try (var p = c.prepareStatement(
                    "INSERT INTO " + indexMeta + " (slot,fingerprint) VALUES (1,?)"
                )) {
                    p.setString(1, fingerprint);
                    one(p.executeUpdate());
                }
            }
            try (var s = c.createStatement();
                var rs = s.executeQuery(
                    "SELECT (SELECT COUNT(*) FROM "
                        + fields
                        + "),(SELECT COUNT(*) FROM "
                        + docs
                        + ")"
                )) {
                if (!rs.next()
                    || rs.getLong(1) != Math.multiplyExact(rs.getLong(2), (long) layout.size())) {
                    throw new StorageException(
                        StorageException.Code.CORRUPT_DATA,
                        "Missing or stale SQL projection rows; verify backup and rebuild in maintenance window"
                    );
                }
            }
            c.commit();
        } catch (SQLException | RuntimeException failure) {
            rollback(c, failure);
            throw failure;
        }
    }

    public static DocumentStore open(
        DataSource source,
        SqlDialect dialect,
        StorageSchema schema,
        StorageLimits limits
    ) {
        return open(source, dialect, schema, limits, ProjectionUpgrade.REQUIRE_CURRENT);
    }

    public static DocumentStore open(
        DataSource source,
        SqlDialect dialect,
        StorageSchema schema,
        StorageLimits limits,
        ProjectionUpgrade upgrade
    ) {
        return new RemoteDocumentStore(
            schema,
            limits,
            new JdbcDocumentStore(source, null, dialect, schema, limits, upgrade)
        );
    }

    public static DocumentStore pooled(
        String url,
        String user,
        String password,
        SqlDialect dialect,
        StorageSchema schema,
        StorageLimits limits,
        int poolSize,
        Duration connectTimeout
    ) {
        return pooled(
            url,
            user,
            password,
            dialect,
            schema,
            limits,
            poolSize,
            connectTimeout,
            ProjectionUpgrade.REQUIRE_CURRENT
        );
    }

    public static DocumentStore pooled(
        String url,
        String user,
        String password,
        SqlDialect dialect,
        StorageSchema schema,
        StorageLimits limits,
        int poolSize,
        Duration connectTimeout,
        ProjectionUpgrade upgrade
    ) {
        if (poolSize < 1 || poolSize > 128) {
            throw new IllegalArgumentException("Invalid pool size");
        }
        HikariConfig c = new HikariConfig();
        c.setJdbcUrl(Objects.requireNonNull(url));
        if (user != null) {
            c.setUsername(user);
        }
        if (password != null) {
            c.setPassword(password);
        }
        c.setMaximumPoolSize(poolSize);
        c.setMinimumIdle(0);
        c.setConnectionTimeout(connectTimeout.toMillis());
        c.setAutoCommit(true);
        if (dialect == SqlDialect.SQLITE) {
            c.setConnectionInitSql("PRAGMA busy_timeout=5000");
        }
        HikariDataSource pool = new HikariDataSource(c);
        try {
            return new RemoteDocumentStore(
                schema,
                limits,
                new JdbcDocumentStore(pool, pool, dialect, schema, limits, upgrade)
            );
        } catch (RuntimeException ex) {
            pool.close();
            throw ex;
        }
    }

    @FunctionalInterface
    private interface SqlWork<R> {
        R run(Connection c) throws SQLException;
    }

    private <R> R connection(String message, SqlWork<R> work) {
        if (transactionConnection != null) {
            if (!transactionActive || transactionOwner != Thread.currentThread()) {
                throw new StorageException(
                    StorageException.Code.OWNERSHIP,
                    "Transaction view cannot escape its owner thread or callback"
                );
            }
            try {
                return work.run(transactionConnection);
            } catch (SQLException e) {
                throw fail(message, e);
            }
        }
        if (Boolean.TRUE.equals(parentTransaction.get())) {
            throw new StorageException(
                StorageException.Code.OWNERSHIP,
                "Use the supplied transaction view, not the parent store"
            );
        }
        try (Connection c = source.getConnection()) {
            return work.run(c);
        } catch (SQLException e) {
            throw fail(message, e);
        }
    }

    public Optional<StorageDocument> read(StorageId id) {
        String hash = encoding.key(id);
        return connection("Read SQL document", c -> Optional.ofNullable(read(c, hash, id)));
    }

    private StorageDocument read(Connection c, String hash, StorageId id) throws SQLException {
        try (var ps = c.prepareStatement("SELECT revision,payload FROM " + docs + " WHERE id_hash=?")) {
            ps.setString(1, hash);
            try (var rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                var doc = encoding.decode(hash, rs.getLong(1), rs.getString(2));
                if (!doc.id().equals(id)) {
                    throw new StorageException(
                        StorageException.Code.CORRUPT_DATA,
                        "SQL identity collision"
                    );
                }
                return doc;
            }
        }
    }

    public OptionalLong countAll() {
        return connection(
            "Count SQL documents",
            c -> {
                try (Statement s = c.createStatement();
                    var rs = s.executeQuery("SELECT COUNT(*) FROM " + docs)) {
                    if (!rs.next()) {
                        throw new StorageException(
                            StorageException.Code.CORRUPT_DATA,
                            "Missing SQL count"
                        );
                    }
                    return OptionalLong.of(rs.getLong(1));
                }
            }
        );
    }

    public List<StorageDocument> scan(int max) {
        return connection(
            "Scan SQL collection",
            c -> {
                try (var ps = c.prepareStatement(
                    "SELECT id_hash,revision,payload FROM " + docs + " LIMIT ?"
                )) {
                    ps.setLong(1, (long) max + 1);
                    var out = new ArrayList<StorageDocument>();
                    long bytes = 0;
                    try (var rs = ps.executeQuery()) {
                        while (rs.next()) {
                            if (out.size() == max) {
                                throw new StorageException(
                                    StorageException.Code.CAPACITY,
                                    "SQL scan capacity"
                                );
                            }
                            String payload = rs.getString(3);
                            bytes = StorageEncoding.addScanBytes(bytes, payload);
                            out.add(encoding.decode(rs.getString(1), rs.getLong(2), payload));
                        }
                    }
                    return List.copyOf(out);
                }
            }
        );
    }

    @Override
    public boolean supportsCount(StoragePredicate predicate) {
        return NativeIndex.countSupported(schema, predicate);
    }

    @Override
    public boolean supportsQuery(StorageQuery query) {
        return NativeIndex.querySupported(schema, query);
    }

    @Override
    public OptionalLong count(StoragePredicate predicate) {
        if (!supportsCount(predicate)) {
            return OptionalLong.empty();
        }
        var filter = new SqlIndexQuery(fields, elements, dialect).where(predicate);
        return connection(
            "Native SQL count",
            c -> {
                try (var p = c.prepareStatement(
                    "SELECT COUNT(*) FROM " + docs + " d WHERE " + filter.sql()
                )) {
                    SqlIndexQuery.bind(p, filter.params());
                    try (var rs = p.executeQuery()) {
                        if (!rs.next()) {
                            throw new StorageException(
                                StorageException.Code.CORRUPT_DATA,
                                "Missing count"
                            );
                        }
                        return OptionalLong.of(rs.getLong(1));
                    }
                }
            }
        );
    }

    @Override
    public Optional<StoragePage<StorageDocument>> query(StorageQuery query) {
        if (!supportsQuery(query)) {
            return Optional.empty();
        }
        return connection(
            "Native SQL query",
            c -> {
                var compiler = new SqlIndexQuery(fields, elements, dialect);
                // SQLite often walks the ORDER BY projection even for highly selective
                // filters. Probe at most budget+1 index hits, and force the equality index
                // as the outer loop only when the candidate set is small. The estimate
                // changes strategy, never which rows match. Concurrent writes remain
                // subject to the same single-query snapshot as the normal route.
                var anchor = dialect == SqlDialect.SQLITE
                    ? compiler.equalityAnchor(query.filter())
                        .filter(a -> selective(c, a, query))
                    : Optional.<SqlIndexQuery.Anchor>empty();
                var statement = buildQuery(compiler, query, anchor);
                try (var p = c.prepareStatement(statement.sql())) {
                    SqlIndexQuery.bind(p, statement.params());
                    var rows = new ArrayList<StorageDocument>();
                    long bytes = 0;
                    boolean more = false;
                    try (var rs = p.executeQuery()) {
                        while (rs.next()) {
                            if (rows.size() == query.limit()) {
                                more = true;
                                break;
                            }
                            String payload = rs.getString(3);
                            bytes = StorageEncoding.addScanBytes(bytes, payload);
                            rows.add(encoding.decode(rs.getString(1), rs.getLong(2), payload));
                        }
                    }
                    return Optional.of(
                        new StoragePage<>(
                            rows,
                            more
                                ? OptionalInt.of(
                                    Math.addExact(
                                        query.offset(),
                                        query.limit()
                                    )
                                )
                                : OptionalInt.empty()
                        )
                    );
                }
            }
        );
    }

    private boolean selective(Connection c, SqlIndexQuery.Anchor anchor, StorageQuery query) {
        // Never perform a collection-wide count just to choose a plan. Broad predicates
        // can benefit from walking the order index and early LIMIT, so retain that plan.
        long budget = Math.min(4096L, Math.max(256L, 16L * ((long) query.limit() + query.offset())));
        var params = new ArrayList<>(anchor.condition().params());
        params.add(budget + 1);
        String probe = "SELECT COUNT(*) FROM (SELECT 1 FROM "
            + fields
            + " f WHERE "
            + anchor.condition().sql()
            + " LIMIT ?) candidates";
        try (var p = c.prepareStatement(probe)) {
            SqlIndexQuery.bind(p, params);
            try (var rs = p.executeQuery()) {
                if (!rs.next()) {
                    throw new StorageException(
                        StorageException.Code.CORRUPT_DATA,
                        "Missing selectivity result"
                    );
                }
                return rs.getLong(1) <= budget;
            }
        } catch (SQLException e) {
            throw fail("Probe SQLite equality selectivity", e);
        }
    }

    private SqlIndexQuery.Fragment buildQuery(
        SqlIndexQuery compiler,
        StorageQuery query,
        Optional<SqlIndexQuery.Anchor> anchor
    ) {
        var filter = compiler.where(anchor.map(SqlIndexQuery.Anchor::residual).orElse(query.filter()));
        var params = new ArrayList<Object>();
        var sql = new StringBuilder("SELECT d.id_hash,d.revision,d.payload FROM ");
        // SQLite CROSS JOIN is a documented loop order constraint (inner-join semantics).
        // Other dialects deliberately keep their optimizer-driven regular joins.
        String join = anchor.isPresent() ? " CROSS JOIN " : " JOIN ";
        if (anchor.isPresent()) {
            sql.append(fields)
                .append(" f CROSS JOIN ")
                .append(docs)
                .append(" d ON d.id_hash=f.id_hash");
        } else {
            sql.append(docs).append(" d");
        }
        var order = new ArrayList<>(query.order());
        order.add(new StorageQuery.Order("_id", StorageQuery.Direction.ASC));
        var sorts = new ArrayList<String>();
        for (int i = 0; i < order.size(); i++) {
            var o = order.get(i);
            String alias = "k" + i;
            sql.append(join)
                .append(fields)
                .append(" ")
                .append(alias)
                .append(" ON ")
                .append(alias)
                .append(".id_hash=d.id_hash AND ")
                .append(alias)
                .append(".field_hash=?");
            params.add(NativeIndex.fieldKey(o.key()));
            String dir = o.direction() == StorageQuery.Direction.ASC ? " ASC" : " DESC";
            sorts.add(alias + ".value_rank" + dir);
            sorts.add(alias + ".sort_key" + dir);
        }
        sql.append(" WHERE ");
        if (anchor.isPresent()) {
            var a = anchor.get().condition();
            sql.append(a.sql()).append(" AND ");
            params.addAll(a.params());
        }
        sql.append(filter.sql())
            .append(" ORDER BY ")
            .append(String.join(",", sorts))
            .append(" LIMIT ? OFFSET ?");
        params.addAll(filter.params());
        params.add((long) query.limit() + 1);
        params.add(query.offset());
        return new SqlIndexQuery.Fragment(sql.toString(), params);
    }

    @Override
    public boolean supportsAtomicBatch() {
        return true;
    }

    @Override
    public StorageBatch.Result batch(StorageBatch batch, int max) {
        var payloads = new HashMap<StorageId, String>();
        var projections = new HashMap<StorageId, Map<String, NativeIndex.Value>>();
        var references = new HashMap<StorageId, Set<UniqueKeys.Key>>();
        var members = new HashMap<StorageId, Set<ElementKeys.Key>>();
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
                        "Atomic batch payload budget"
                    );
                }
                payloads.put(edit.id(), payload);
                projections.put(edit.id(), layout.project(value));
                references.put(edit.id(), UniqueKeys.project(schema, value));
                members.put(edit.id(), ElementKeys.project(schema, value));
            }
        }
        return connection(
            "SQL atomic bulk",
            c -> {
                boolean own = transactionConnection == null;
                Savepoint savepoint = null;
                if (own) {
                    c.setAutoCommit(false);
                } else {
                    savepoint = c.setSavepoint();
                }
                try {
                    try (var statement = c.createStatement()) {
                        statement.executeUpdate(
                            "UPDATE " + meta + " SET clock=clock WHERE slot=1"
                        );
                    }
                    try (var s = c.createStatement();
                        var rs = s.executeQuery(
                            "SELECT fingerprint FROM "
                                + indexMeta
                                + " WHERE slot=1"
                        )) {
                        if (!rs.next() || !layout.fingerprint().equals(rs.getString(1))) {
                            throw new StorageException(
                                StorageException.Code.OWNERSHIP,
                                "SQL index layout changed"
                            );
                        }
                    }
                    long clock, count;
                    try (var s = c.createStatement();
                        var rs = s.executeQuery(
                            "SELECT clock,doc_count,doc_limit FROM "
                                + meta
                                + " WHERE slot=1"
                        )) {
                        if (!rs.next() || rs.getInt(3) != max) {
                            throw new StorageException(
                                StorageException.Code.CORRUPT_DATA,
                                "Batch capacity mismatch"
                            );
                        }
                        clock = rs.getLong(1);
                        count = rs.getLong(2);
                    }
                    var prior = new HashMap<StorageId, StorageDocument>();
                    var hashes = batch.edits().stream().map(e -> encoding.key(e.id())).toList();
                    String placeholders = String.join(",", Collections.nCopies(hashes.size(), "?"));
                    try (var p = c.prepareStatement(
                        "SELECT id_hash,revision,payload FROM "
                            + docs
                            + " WHERE id_hash IN ("
                            + placeholders
                            + ")"
                    )) {
                        for (int k = 0; k < hashes.size(); k++) {
                            p.setString(k + 1, hashes.get(k));
                        }
                        long previousBytes = 0;
                        try (var rs = p.executeQuery()) {
                            while (rs.next()) {
                                String payload = rs.getString(3);
                                previousBytes = StorageEncoding.addScanBytes(previousBytes, payload);
                                var row = encoding.decode(
                                    rs.getString(1),
                                    rs.getLong(2),
                                    payload
                                );
                                prior.put(row.id(), row);
                            }
                        }
                    }
                    var plan = BatchSupport.plan(batch, prior, clock, count, max);
                    if (!plan.result().committed()) {
                        if (own) {
                            c.rollback();
                        } else {
                            c.rollback(savepoint);
                            c.releaseSavepoint(savepoint);
                        }
                        return plan.result();
                    }
                    if (!plan.changes().isEmpty()) {
                        // All old references removed before inserting new ones, allowing atomic
                        // alias exchanges.
                        if (UniqueKeys.enabled(schema)) {
                            try (var p = c.prepareStatement(
                                "DELETE FROM "
                                    + unique
                                    + " WHERE field_hash=? AND key_bytes=? AND id_hash=?"
                            )) {
                                for (var change : plan.changes()) {
                                    if (change.old() != null) {
                                        for (var key : UniqueKeys.project(
                                            schema,
                                            change.old().data()
                                        )) {
                                            p.setString(1, key.fieldHash());
                                            p.setBytes(2, key.bytes());
                                            p.setString(3, encoding.key(change.id()));
                                            p.addBatch();
                                        }
                                    }
                                }
                                checkBatch(p.executeBatch());
                            }
                        }
                        try (var inserts = c.prepareStatement(
                            "INSERT INTO "
                                + docs
                                + " (id_hash,revision,payload) VALUES (?,?,?)"
                        );
                            var updates = c.prepareStatement(
                                "UPDATE "
                                    + docs
                                    + " SET revision=?,payload=? WHERE id_hash=? AND revision=?"
                            );
                            var deletes = c.prepareStatement(
                                "DELETE FROM "
                                    + docs
                                    + " WHERE id_hash=? AND revision=?"
                            );
                            var removeProjection = c.prepareStatement(
                                "DELETE FROM " + fields + " WHERE id_hash=?"
                            );
                            var addProjection = c.prepareStatement(
                                "INSERT INTO "
                                    + fields
                                    + " (id_hash,field_hash,value_rank,sort_key,text_raw,text_fold) VALUES (?,?,?,?,?,?)"
                            )) {
                            for (var change : plan.changes()) {
                                String hash = encoding.key(change.id());
                                if (change.old() != null) {
                                    removeProjection.setString(1, hash);
                                    removeProjection.addBatch();
                                }
                                if (change.next() == null) {
                                    deletes.setString(1, hash);
                                    deletes.setLong(2, change.old().revision());
                                    deletes.addBatch();
                                } else {
                                    String payload = payloads.get(change.id());
                                    if (change.old() == null) {
                                        inserts.setString(1, hash);
                                        inserts.setLong(2, change.revision());
                                        inserts.setString(3, payload);
                                        inserts.addBatch();
                                    } else {
                                        updates.setLong(1, change.revision());
                                        updates.setString(2, payload);
                                        updates.setString(3, hash);
                                        updates.setLong(4, change.old().revision());
                                        updates.addBatch();
                                    }
                                    for (var e : projections.get(change.id()).entrySet()) {
                                        var v = e.getValue();
                                        addProjection.setString(1, hash);
                                        addProjection.setString(2, e.getKey());
                                        addProjection.setInt(3, v.rank());
                                        addProjection.setBytes(4, v.key());
                                        addProjection.setBytes(5, v.original());
                                        addProjection.setBytes(6, v.folded());
                                        addProjection.addBatch();
                                    }
                                }
                            }
                            for (int n : removeProjection.executeBatch()) {
                                if (n != layout.size() && n != Statement.SUCCESS_NO_INFO) {
                                    throw new StorageException(
                                        StorageException.Code.CORRUPT_DATA,
                                        "Missing bulk projection rows"
                                    );
                                }
                            }
                            checkBatch(deletes.executeBatch());
                            checkBatch(updates.executeBatch());
                            checkBatch(inserts.executeBatch());
                            checkBatch(addProjection.executeBatch());
                        }
                        if (UniqueKeys.enabled(schema)) {
                            try (var p = c.prepareStatement(
                                "INSERT INTO "
                                    + unique
                                    + " (field_hash,key_bytes,id_hash) VALUES (?,?,?)"
                            )) {
                                for (var change : plan.changes()) {
                                    if (change.next() != null) {
                                        for (var key : references.get(change.id())) {
                                            p.setString(1, key.fieldHash());
                                            p.setBytes(2, key.bytes());
                                            p.setString(3, encoding.key(change.id()));
                                            p.addBatch();
                                        }
                                    }
                                }
                                checkBatch(p.executeBatch());
                            } catch (SQLException e) {
                                if (integrity(e)) {
                                    throw new StorageException(
                                        StorageException.Code.CONSTRAINT,
                                        "Bulk unique key collision",
                                        e
                                    );
                                }
                                throw e;
                            }
                        }
                        if (ElementKeys.enabled(schema)) {
                            for (var change : plan.changes()) {
                                changeElements(
                                    c,
                                    encoding.key(change.id()),
                                    change.old() == null
                                        ? Set.of()
                                        : ElementKeys.project(
                                            schema,
                                            change.old().data()
                                        ),
                                    change.next() == null
                                        ? Set.of()
                                        : members.get(change.id())
                                );
                            }
                        }
                        try (var p = c.prepareStatement(
                            "UPDATE "
                                + meta
                                + " SET clock=?,doc_count=? WHERE slot=1"
                        )) {
                            p.setLong(1, plan.clock());
                            p.setLong(2, plan.count());
                            one(p.executeUpdate());
                        }
                    }
                    if (own) {
                        commit(c);
                    } else {
                        c.releaseSavepoint(savepoint);
                    }
                    return plan.result();
                } catch (SQLException | RuntimeException | Error failure) {
                    try {
                        if (own) {
                            c.rollback();
                        } else {
                            c.rollback(savepoint);
                            c.releaseSavepoint(savepoint);
                        }
                    } catch (SQLException rollback) {
                        failure.addSuppressed(rollback);
                    }
                    throw failure;
                }
            }
        );
    }

    private static void checkBatch(int[] counts) {
        for (int n : counts) {
            if (n != 1 && n != Statement.SUCCESS_NO_INFO) {
                throw new StorageException(
                    StorageException.Code.CORRUPT_DATA,
                    "Unexpected native bulk affected rows"
                );
            }
        }
    }

    public long write(StorageId id, long expected, DataValue.ObjectValue value, int max) {
        String hash = encoding.key(id), payload = value == null ? null : encoding.encode(value);
        var projected = value == null ? Map.<String, NativeIndex.Value>of() : layout.project(value);
        var nextUnique = value == null ? Set.<UniqueKeys.Key>of() : UniqueKeys.project(schema, value);
        var nextElements = value == null ? Set.<ElementKeys.Key>of() : ElementKeys.project(schema, value);
        return connection(
            "SQL write",
            c -> {
                boolean own = transactionConnection == null;
                Savepoint savepoint = null;
                if (own) {
                    c.setAutoCommit(false);
                } else {
                    savepoint = c.setSavepoint();
                }
                try {
                    long revision = writeOn(
                        c,
                        hash,
                        id,
                        expected,
                        payload,
                        projected,
                        nextUnique,
                        nextElements,
                        max
                    );
                    if (revision == 0) {
                        if (own) {
                            c.rollback();
                        } else {
                            c.rollback(savepoint);
                        }
                    } else if (own) {
                        commit(c);
                    }
                    if (!own) {
                        c.releaseSavepoint(savepoint);
                    }
                    return revision;
                } catch (SQLException | RuntimeException | Error failure) {
                    try {
                        if (own) {
                            c.rollback();
                        } else {
                            c.rollback(savepoint);
                            c.releaseSavepoint(savepoint);
                        }
                    } catch (SQLException rollback) {
                        failure.addSuppressed(rollback);
                    }
                    throw failure;
                }
            }
        );
    }

    private long writeOn(
        Connection c,
        String hash,
        StorageId id,
        long expected,
        String payload,
        Map<String, NativeIndex.Value> projected,
        Set<UniqueKeys.Key> nextUnique,
        Set<ElementKeys.Key> nextElements,
        int max
    )
        throws SQLException {
        // Acquire global revision writer row/database lock. CAS+projection+metadata commit
        // together.
        try (var ps = c.prepareStatement(
            "UPDATE " + meta + " SET clock=clock+1 WHERE slot=1 AND clock < ?"
        )) {
            ps.setLong(1, Long.MAX_VALUE);
            if (ps.executeUpdate() != 1) {
                throw new StorageException(
                    StorageException.Code.CAPACITY,
                    "SQL revision overflow or missing metadata"
                );
            }
        }
        try (var p = c.prepareStatement("SELECT fingerprint FROM " + indexMeta + " WHERE slot=1");
            var rs = p.executeQuery()) {
            if (!rs.next() || !layout.fingerprint().equals(rs.getString(1))) {
                throw new StorageException(
                    StorageException.Code.OWNERSHIP,
                    "SQL index layout changed; reopen with current schema"
                );
            }
        }
        var old = read(c, hash, id);
        if ((old == null ? 0 : old.revision()) != expected) {
            return 0;
        }
        long revision, count;
        int capacity;
        try (var s = c.createStatement();
            var rs = s.executeQuery(
                "SELECT clock,doc_count,doc_limit FROM "
                    + meta
                    + " WHERE slot=1"
            )) {
            if (!rs.next()) {
                throw new StorageException(
                    StorageException.Code.CORRUPT_DATA,
                    "Missing SQL metadata"
                );
            }
            revision = rs.getLong(1);
            count = rs.getLong(2);
            capacity = rs.getInt(3);
        }
        if (max != capacity || count < 0 || count > capacity || (old != null && count == 0)) {
            throw new StorageException(
                StorageException.Code.CORRUPT_DATA,
                "SQL capacity/count mismatch"
            );
        }
        if (payload != null && old == null && count >= capacity) {
            throw new StorageException(StorageException.Code.CAPACITY, "SQL collection full");
        }
        int delta = old == null ? 1 : payload == null ? -1 : 0;
        if (payload == null) {
            if (old == null) {
                throw new IllegalArgumentException("Delete absent");
            }
            try (var p = c.prepareStatement("DELETE FROM " + docs + " WHERE id_hash=? AND revision=?")) {
                p.setString(1, hash);
                p.setLong(2, expected);
                one(p.executeUpdate());
            }
        } else if (old == null) {
            try (var p = c.prepareStatement(
                "INSERT INTO " + docs + " (id_hash,revision,payload) VALUES (?,?,?)"
            )) {
                p.setString(1, hash);
                p.setLong(2, revision);
                p.setString(3, payload);
                one(p.executeUpdate());
            }
        } else {
            try (var p = c.prepareStatement(
                "UPDATE "
                    + docs
                    + " SET revision=?,payload=? WHERE id_hash=? AND revision=?"
            )) {
                p.setLong(1, revision);
                p.setString(2, payload);
                p.setString(3, hash);
                p.setLong(4, expected);
                one(p.executeUpdate());
            }
        }
        if (old == null && payload != null) {
            insertProjection(c, hash, projected);
        } else if (payload == null) {
            try (var p = c.prepareStatement("DELETE FROM " + fields + " WHERE id_hash=?")) {
                p.setString(1, hash);
                if (p.executeUpdate() != layout.size()) {
                    throw new StorageException(
                        StorageException.Code.CORRUPT_DATA,
                        "SQL projection row count mismatch"
                    );
                }
            }
        } else {
            updateProjection(c, hash, layout.project(old.data()), projected);
        }
        changeUnique(
            c,
            hash,
            old == null ? Set.of() : UniqueKeys.project(schema, old.data()),
            nextUnique
        );
        changeElements(
            c,
            hash,
            old == null ? Set.of() : ElementKeys.project(schema, old.data()),
            nextElements
        );
        if (delta != 0) {
            try (var p = c.prepareStatement(
                "UPDATE " + meta + " SET doc_count=doc_count+? WHERE slot=1"
            )) {
                p.setInt(1, delta);
                one(p.executeUpdate());
            }
        }
        return revision;
    }

    private void changeUnique(
        Connection c,
        String hash,
        Set<UniqueKeys.Key> old,
        Set<UniqueKeys.Key> next
    )
        throws SQLException {
        if (old.equals(next)) {
            return;
        }
        var removed = new LinkedHashSet<>(old);
        removed.removeAll(next);
        var added = new LinkedHashSet<>(next);
        added.removeAll(old);
        if (!removed.isEmpty()) {
            try (var p = c.prepareStatement(
                "DELETE FROM "
                    + unique
                    + " WHERE field_hash=? AND key_bytes=? AND id_hash=?"
            )) {
                for (var key : removed) {
                    p.setString(1, key.fieldHash());
                    p.setBytes(2, key.bytes());
                    p.setString(3, hash);
                    p.addBatch();
                }
                for (int n : p.executeBatch()) {
                    if (n != 1 && n != Statement.SUCCESS_NO_INFO) {
                        throw new StorageException(
                            StorageException.Code.CORRUPT_DATA,
                            "SQL unique reference missing"
                        );
                    }
                }
            }
        }
        if (!added.isEmpty()) {
            try (var p = c.prepareStatement(
                "INSERT INTO "
                    + unique
                    + " (field_hash,key_bytes,id_hash) VALUES (?,?,?)"
            )) {
                for (var key : added) {
                    p.setString(1, key.fieldHash());
                    p.setBytes(2, key.bytes());
                    p.setString(3, hash);
                    p.addBatch();
                }
                for (int n : p.executeBatch()) {
                    if (n != 1 && n != Statement.SUCCESS_NO_INFO) {
                        throw new StorageException(
                            StorageException.Code.CORRUPT_DATA,
                            "SQL unique insert failed"
                        );
                    }
                }
            } catch (SQLException e) {
                if (integrity(e)) {
                    throw new StorageException(
                        StorageException.Code.CONSTRAINT,
                        "Unique secondary key or alias already claimed",
                        e
                    );
                }
                throw e;
            }
        }
    }

    private void changeElements(
        Connection c,
        String hash,
        Set<ElementKeys.Key> old,
        Set<ElementKeys.Key> next
    )
        throws SQLException {
        if (old.equals(next)) {
            return;
        }
        var remove = new HashSet<>(old);
        remove.removeAll(next);
        var add = new HashSet<>(next);
        add.removeAll(old);
        if (!remove.isEmpty()) {
            try (var p = c.prepareStatement(
                "DELETE FROM "
                    + elements
                    + " WHERE field_hash=? AND key_bytes=? AND id_hash=?"
            )) {
                for (var key : remove) {
                    p.setString(1, key.fieldHash());
                    p.setBytes(2, key.bytes());
                    p.setString(3, hash);
                    p.addBatch();
                }
                checkBatch(p.executeBatch());
            }
        }
        if (!add.isEmpty()) {
            try (var p = c.prepareStatement(
                "INSERT INTO "
                    + elements
                    + " (field_hash,key_bytes,id_hash) VALUES (?,?,?)"
            )) {
                for (var key : add) {
                    p.setString(1, key.fieldHash());
                    p.setBytes(2, key.bytes());
                    p.setString(3, hash);
                    p.addBatch();
                }
                checkBatch(p.executeBatch());
            }
        }
    }

    private static boolean integrity(SQLException e) {
        for (SQLException cur = e; cur != null; cur = cur.getNextException()) {
            if (cur instanceof SQLIntegrityConstraintViolationException
                || cur.getSQLState() != null && cur.getSQLState().startsWith("23")
                || (cur.getErrorCode() & 0xff) == 19) {
                return true;
            }
        }
        return false;
    }

    @Override
    public Optional<StorageDocument> lookupUnique(UniqueKeys.Key key) {
        if (!UniqueKeys.enabled(schema)) {
            throw new StorageException(
                StorageException.Code.UNSUPPORTED,
                "No configured unique fields"
            );
        }
        return connection(
            "SQL unique lookup",
            c -> {
                try (var p = c.prepareStatement(
                    "SELECT u.id_hash,d.revision,d.payload FROM "
                        + unique
                        + " u LEFT JOIN "
                        + docs
                        + " d ON d.id_hash=u.id_hash WHERE u.field_hash=? AND u.key_bytes=?"
                )) {
                    p.setString(1, key.fieldHash());
                    p.setBytes(2, key.bytes());
                    try (var rs = p.executeQuery()) {
                        if (!rs.next()) {
                            return Optional.empty();
                        }
                        String payload = rs.getString(3);
                        if (payload == null) {
                            throw new StorageException(
                                StorageException.Code.CORRUPT_DATA,
                                "SQL unique reference orphan"
                            );
                        }
                        return Optional.of(
                            encoding.decode(rs.getString(1), rs.getLong(2), payload)
                        );
                    }
                }
            }
        );
    }

    private void insertProjection(
        Connection c,
        String hash,
        Map<String, NativeIndex.Value> projected
    )
        throws SQLException {
        try (var p = c.prepareStatement(
            "INSERT INTO "
                + fields
                + " (id_hash,field_hash,value_rank,sort_key,text_raw,text_fold) VALUES (?,?,?,?,?,?)"
        )) {
            for (var e : projected.entrySet()) {
                var v = e.getValue();
                p.setString(1, hash);
                p.setString(2, e.getKey());
                p.setInt(3, v.rank());
                p.setBytes(4, v.key());
                p.setBytes(5, v.original());
                p.setBytes(6, v.folded());
                p.addBatch();
            }
            for (int n : p.executeBatch()) {
                if (n != 1 && n != Statement.SUCCESS_NO_INFO) {
                    throw new StorageException(
                        StorageException.Code.CORRUPT_DATA,
                        "SQL index insert failed"
                    );
                }
            }
        }
    }

    private void updateProjection(
        Connection c,
        String hash,
        Map<String, NativeIndex.Value> old,
        Map<String, NativeIndex.Value> next
    )
        throws SQLException {
        try (var p = c.prepareStatement(
            "UPDATE "
                + fields
                + " SET value_rank=?,sort_key=?,text_raw=?,text_fold=? WHERE id_hash=? AND field_hash=?"
        )) {
            for (var e : next.entrySet()) {
                var v = e.getValue();
                if (v.equals(old.get(e.getKey()))) {
                    continue;
                }
                p.setInt(1, v.rank());
                p.setBytes(2, v.key());
                p.setBytes(3, v.original());
                p.setBytes(4, v.folded());
                p.setString(5, hash);
                p.setString(6, e.getKey());
                p.addBatch();
            }
            for (int n : p.executeBatch()) {
                if (n != 1 && n != Statement.SUCCESS_NO_INFO) {
                    throw new StorageException(
                        StorageException.Code.CORRUPT_DATA,
                        "Missing SQL projection row"
                    );
                }
            }
        }
    }

    @Override
    public boolean supportsTransactions() {
        return transactionConnection == null;
    }

    @Override
    public <R> R transaction(Function<RemoteDocumentStore.Backend, R> work) {
        Objects.requireNonNull(work);
        if (!supportsTransactions()) {
            throw new StorageException(
                StorageException.Code.UNSUPPORTED,
                "Nested transaction unsupported"
            );
        }
        return connection(
            "SQL application transaction",
            c -> {
                c.setAutoCommit(false);
                parentTransaction.set(true);
                var scoped = new JdbcDocumentStore(this, c);
                try {
                    R result = work.apply(scoped);
                    commit(c);
                    return result;
                } catch (RuntimeException | Error failure) {
                    rollback(c, failure);
                    throw failure;
                } finally {
                    scoped.transactionActive = false;
                    parentTransaction.remove();
                }
            }
        );
    }

    @Override
    public boolean supportsGroup(List<RemoteDocumentStore.Backend> backends) {
        return transactionConnection == null
            && backends.size() >= 2
            && backends.stream()
                .allMatch(
                    b -> b instanceof JdbcDocumentStore j
                        && j.transactionConnection == null
                        && j.source == source
                        && j.dialect == dialect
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
                "Group requires one exact shared DataSource and SQL dialect"
            );
        }
        var parents = backends.stream().map(JdbcDocumentStore.class::cast).toList();
        if (parents.stream().anyMatch(p -> Boolean.TRUE.equals(p.parentTransaction.get()))) {
            throw new StorageException(StorageException.Code.OWNERSHIP, "Nested group transaction");
        }
        return connection(
            "SQL multi-collection transaction",
            c -> {
                c.setAutoCommit(false);
                var scoped = new ArrayList<JdbcDocumentStore>();
                try {
                    // Writer locks acquired in stable physical-table order for intersecting
                    // groups.
                    for (var p : parents.stream()
                        .sorted(Comparator.comparing(x -> x.meta))
                        .toList()) {
                        try (var s = c.createStatement()) {
                            s.executeUpdate(
                                "UPDATE " + p.meta + " SET clock=clock WHERE slot=1"
                            );
                        }
                    }
                    for (var p : parents) {
                        p.parentTransaction.set(true);
                        scoped.add(new JdbcDocumentStore(p, c));
                    }
                    R result = work.apply(new ArrayList<RemoteDocumentStore.Backend>(scoped));
                    commit(c);
                    return result;
                } catch (SQLException | RuntimeException | Error failure) {
                    rollback(c, failure);
                    throw failure;
                } finally {
                    scoped.forEach(v -> v.transactionActive = false);
                    parents.forEach(p -> p.parentTransaction.remove());
                }
            }
        );
    }

    private static void commit(Connection c) {
        try {
            c.commit();
        } catch (SQLException e) {
            throw new StorageException(
                StorageException.Code.COMMIT_UNKNOWN,
                "SQL commit could not be confirmed; reconcile before retry",
                e
            );
        }
    }

    private static void rollback(Connection c, Throwable failure) {
        try {
            c.rollback();
        } catch (SQLException rollback) {
            failure.addSuppressed(rollback);
        }
    }

    private static void one(int n) {
        if (n != 1) {
            throw new StorageException(
                StorageException.Code.CORRUPT_DATA,
                "Unexpected SQL affected rows"
            );
        }
    }

    private static StorageException fail(String message, SQLException e) {
        return new StorageException(
            StorageException.Code.IO,
            message + " (outcome may be uncertain) [SQLState=" + e.getSQLState() + "]",
            e
        );
    }

    @Override
    public void close() {
        if (transactionConnection != null) {
            transactionActive = false;
            return;
        }
        if (owned != null) {
            try {
                owned.close();
            } catch (Exception e) {
                throw new StorageException(StorageException.Code.IO, "Close owned JDBC pool", e);
            }
        }
    }
}
