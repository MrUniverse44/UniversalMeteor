# Storage engines and transactions

All engines implement `DocumentStore`. The neutral payload is authoritative, with typed validation and persistent revisions. Engine-specific projection tables/indexes are implementation details, not tables for external writers.

## Choose an engine

| Artifact | Factory | Characteristics |
| --- | --- | --- |
| storage-runtime | MemoryDocumentStore | In-memory reference engine; no durability |
| storage-yaml | YamlDocumentStore.open(root, schema) | Bounded local file with lease and atomic replacement; no large-database guarantee |
| storage-sqlite | SqliteStorage.connect(...) | Local SQLite transaction; JDBC driver |
| storage-mariadb | MariaDbStorage.connect(...) | MariaDB JDBC, HikariCP, InnoDB |
| storage-mysql | MySqlStorage.connect(...) | MySQL Connector/J, HikariCP, InnoDB |
| storage-postgresql | PostgreSqlStorage.connect(...) | PostgreSQL JDBC, SQL transactions |
| storage-mongodb | MongoStorage.connect(uri, database, schema, limits, mode) | Standalone per-document CAS or transactional replica/sharded mode |
| storage-valkey | ValkeyStorage.connect(config, namespace, schema, limits) | Valkey hashes, Lua CAS and exact lexicographic indexes; single-node client |

Factories with `connect` own created pools/clients, while suitable `open` overloads borrow a supplied client. Larger applications should share pools/clients across repositories, and close the repositories before those shared resources. Use secret references/environment variables for credentials, configure driver socket/query deadlines and TLS/ACLs, and never use production databases as integration-test fixtures.

SQLite example after choosing an entity codec:

```java
import me.blueslime.meteor.storage.api.*;
import me.blueslime.meteor.storage.sqlite.SqliteStorage;
import java.time.Duration;

DocumentStore store = SqliteStorage.connect(
    "jdbc:sqlite:data/accounts.db",
    null,
    null,
    codec.schema(),
    StorageLimits.defaults(),
    2,
    Duration.ofSeconds(5)
);
// Transfer ownership to StorageRuntime.open(codec, store).
```

Use JDBC URLs `jdbc:mariadb://…`, `jdbc:mysql://…` and `jdbc:postgresql://…` with the corresponding class. For MongoDB explicitly choose the topology: `Mode.TRANSACTIONAL` requires a transaction-capable deployment; standalone uses atomic per-document CAS and conservative capacity reservations that may need offline reconciliation after interruption. Valkey requires reliable persistence, backups and a non-evicting database/key policy. Its client does not provide Sentinel or Cluster routing.

## Indexes, plans and pagination

Index only fields used in queries. Manual fields:

```java
import me.blueslime.meteor.storage.api.*;
import me.blueslime.meteor.serialization.api.Codecs;
import java.math.BigDecimal;

var id = StorageField.id(Codecs.STRING);
var amount = StorageField.required("amount", Codecs.DECIMAL).indexed();
var email = StorageField.required("email", Codecs.STRING).secondary();
var description = StorageField.required("description", Codecs.STRING).unindexed();

var predicate = StoragePredicate.and(
    amount.gte(new BigDecimal("10.01")),
    email.startsWith("ana", StoragePredicate.Case.INSENSITIVE)
);

var query = StorageQuery.where(predicate)
    .orderBy(amount, StorageQuery.Direction.DESC)
    .page(50, 0)
    .nativeOnly();
```

Inspect `repository.queryPlan(query)` and `repository.count(predicate, QueryMode.REQUIRE_NATIVE)`.

| QueryPlan | Interpretation |
| --- | --- |
| DIRECT_IDENTITIES | Bounded set of primary-ID lookups |
| NATIVE | Predicate, order and page evaluated in engine |
| NATIVE_CANDIDATES | Bounded native selection followed by neutral residual evaluation |
| BOUNDED_SCAN | Reference evaluator under scan limits |

`nativeOnly()` / `REQUIRE_NATIVE` rejects unsupported full native plans rather than pretending that a scan is native. SQL and MongoDB maintain exact scalar projections with native predicates and order; comparisons preserve neutral decimal and missing/null semantics. Literal text operations are not arbitrary regex. Valkey supports lexicographic range counts, equality/text-prefix and declared nested/element indexes, but supported pages may still be `NATIVE_CANDIDATES` requiring residual sorting/filtering. Memory/YAML are reference engines.

Supported scalar primary ID and bounded primitive/UUID indexes are automatic. String secondary fields also have automatic indexes. Other scalar indexes use `indexed()` / `@StorageKey(indexed=true)`; remove unused automatic indexes with `unindexed()` except the primary ID. Index key sizes and field counts are bounded and not silently truncated. Indexing adds space and write amplification.

For nested data, declare explicit projections:

```java
var profile = StorageField.required("profile", Codecs.OBJECT).indexPath("address", "city");
var tags = StorageField.required("tags", Codecs.list(Codecs.STRING)).indexElements();
var city = StoragePath.of("profile", "address", "city");
var match = StoragePredicate.and(
    city.eq(DataValue.string("Quito")),
    StoragePredicate.contains(tags, "meteor")
);
```

Object paths use literal segments, not arbitrary SQL or BSON expressions; arrays cannot be traversed by index. Declared scalar leaves/membership get native support where applicable; other cases fall back only within allowed bounds. Compound keyset pagination obtains `StoragePage.nextCursor()` and calls `query.after(cursor)` on the same query; it validates collection/version/order and includes a stable ID tie-breaker. It does not promise a continuous snapshot under concurrent independent writes.

## Unique aliases and references

```java
var email = StorageField.nullable("email", Codecs.STRING).unique();
var aliases = StorageField.required("aliases", Codecs.list(Codecs.STRING)).uniqueAlias();
var owner = store.lookupUnique(aliases, DataValue.string("nickname"));
var ref = StorageReference.snapshot(store.schema(), owner.orElseThrow());
var sameRevision = store.resolve(ref);
```

EXACT uniqueness is scalar; ALIAS case-normalizes text or a list of textual aliases with Locale.ROOT (not accent folding). Null/missing reserve no key, and repeated aliases inside a document coalesce. Uniqueness is per field/collection, not global. `StorageReference` carries collection + ID with optional revision; it is not a cross-collection foreign key or cascade policy.

## Transactions and batches

| Capability | Engines |
| --- | --- |
| Atomic conditional single-document mutation | All |
| Application transaction | JDBC and transactional MongoDB |
| Multi-collection group transaction | Same DataSource + dialect (JDBC), or same MongoClient with transactional mode |
| Atomic bulk writes | JDBC, transactional MongoDB, Memory, YAML |
| No group transactions or atomic batch | Mongo standalone, Valkey |

Always test `supportsTransactions()`, `supportsAtomicBatch()` or `RemoteDocumentStore.supportsGroupTransaction(...)` first. Only use the transaction-provided view synchronously inside the callback. Never call the parent repository from inside the callback, capture the view for later use or dispatch work to another thread.

```java
repository.inTransaction(tx -> {
    var existing = tx.find(accountId).orElseThrow();
    var debit = tx.mutate(accountId, StorageMutation.builder()
        .expectRevision(existing.revision())
        .when(amount.gte(cost))
        .increment(amount, cost.negate())
        .build());
    if (!debit.applied()) {
        throw new IllegalStateException("Debit rejected");
    }
    return null;
});
```

If a business operation requires multiple collections, use the group transaction view on the same resource:

```java
RemoteDocumentStore.groupTransaction(List.of(accounts, ledger), group -> {
    var accountTx = group.typed(accounts, accountCodec);
    var ledgerTx = group.typed(ledger, ledgerCodec);
    // Perform all mutations on these scoped views.
    return null;
});
```

Callbacks are not automatically replayed. An exception aborts the transaction where supported; unknown commit outcome still requires reconciliation. The JDBC connection's isolation governs reads; no distributed transaction or guarantee over external side effects exists. Native batch is bounded to 128 distinct IDs and 16 MiB new payload. Conflict/revision/unique constraint rejects the batch as a whole on supported engines.

## Offline projection upgrade

Changes to the set of physical indexes alter the projection fingerprint. For existing non-empty data, take a verified backup, stop **every** writer (including older versions), explicitly open the engine with `ProjectionUpgrade.REBUILD_OFFLINE`, validate counts, IDs, revisions, uniqueness and queries, then reopen normally. Never run old and new writers on the same data. This operation rebuilds v4 projections, not v3 physical data; use [Storage Migration](Storage-Migration) for that task.
