# Storage

Meteor storage separates typed entity mapping, a neutral document contract, asynchronous execution, and persistence drivers. It does not require MongoDB/BSON to serialize an entity. Select your engine instead of importing `storage-all` unless you actually need all the drivers.

## Model and generated codec

Depend on `storage-api`, `storage-codec`, and a selected engine such as `storage-yaml`. Add `storage-processor` to the Maven compiler annotation processor path as described in [Code Generation and IDE](Code-Generation-and-IDE). Annotate a public model with an explicit collection and schema version.

```java
import me.blueslime.meteor.storage.interfaces.*;
import java.util.List;
import java.util.UUID;

@StorageCodecModel(collection = "economy:accounts", version = 1)
public record Account(
    @StorageIdentifier UUID id,
    @StorageKey(key = "balance", optional = true, defaultValue = "0") int money,
    @StorageExtraIdentifier String username,
    List<String> tags
) implements StorageObject {}
```

The processor generates `AccountStorageCodec.INSTANCE` and typed fields `FIELD_id`, `FIELD_money`, `FIELD_username`, `FIELD_tags`, avoiding per-record reflective lookups. API annotations support primary identity, aliases, field keys, ignored values, constructors, explicit defaults, adapters and index definitions. Primary identity encodes as `_id` and must be a non-empty string or exact number. Do not change physical collection identity automatically when renaming a Java class.

The standard codec path works for records and accessible constructors/getters/setters. Use an explicit manual codec for special invariants, or the scoped reflective mapper for unsupported inherited/private/complex models:

```java
var codec = ReflectiveStorageCodecs.create(
    Account.class,
    UUID.class,
    NamespacedKey.parse("economy:accounts"),
    1
);
```

Reflection builds reusable plans, not a raw per-document field scan. Access may require package openness under JPMS. Unsupported shapes or ambiguous constructors fail explicitly.

## Typed repositories

```java
import me.blueslime.meteor.core.concurrency.TaskLimits;
import me.blueslime.meteor.storage.api.*;
import me.blueslime.meteor.storage.runtime.StorageRuntime;
import me.blueslime.meteor.storage.yaml.YamlDocumentStore;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

UUID id = UUID.randomUUID();
var codec = AccountStorageCodec.INSTANCE;

try (var runtime = StorageRuntime.virtual("accounts", TaskLimits.of(8, 128))) {
    var repository = runtime.open(codec, YamlDocumentStore.open(Path.of("data"), codec.schema()));

    repository.upsert(new Account(id, 100, "Alex", List.of("vip")));
    var stored = repository.find(id).orElseThrow();

    var mutation = StorageMutation.builder()
        .expectRevision(stored.revision())
        .when(AccountStorageCodec.FIELD_money.gte(50))
        .increment(AccountStorageCodec.FIELD_money, -50)
        .addUnique(AccountStorageCodec.FIELD_tags, "member")
        .build();

    var change = repository.mutateAsync(id, mutation);
    // On an independent control thread only:
    var outcome = change.await().orThrow();
    if (!outcome.applied()) {
        // Inspect the explicit conflict/condition result.
    }
}
```

The typed operations include `find`, `insert` (create only), `upsert` (explicit create or overwrite), `replace`, `mutate`, `delete`, `query` and `count`. They have asynchronous counterparts (for example `findAsync`, `queryAsync`). Async input is encoded before worker scheduling to avoid races with mutable entity state. `StorageRuntime` can also borrow an application-owned task executor; close it and its repositories before the external pool and client resources. On native platforms schedule replies on the appropriate lane; never join a database future on a tick/region thread.

Applied writes allocate a persistent collection-wide revision. Delete advances the clock, so old revisions cannot match an independently reinserted ID. Reads and unchanged writes do not allocate new revisions. Distinguish `APPLIED`, `NO_CHANGE`, `NOT_FOUND`, `CONFLICT`, `CONDITION_FAILED` and constraint outcomes. I/O failures, invalid schema or unknown commit outcomes are errors, not empty results. Do not blindly retry increments after unknown outcomes.

## General-purpose mapper (without a database)

Use `StorageMapper.standard()` from `storage-codec`. It supports strict scalar types, exact integers/decimals, UUID, common time types, arrays and byte arrays (canonical Base64), generic collections and typed map keys, records, inherited/nested fields, optional values and explicit adapters:

```java
import me.blueslime.meteor.storage.codec.*;
import me.blueslime.meteor.serialization.json.JsonFormat;
import java.util.List;
import java.util.Map;

record Stats(int wins, long score) {}

var mapper = StorageMapper.standard();
var type = new StorageTypeRef<Map<Integer, List<Stats>>>() {};
var input = Map.of(1, List.of(new Stats(12, 9007199254740993L)));

var tree = mapper.encode(input, type);
var restored = mapper.decode(tree, type);

var format = new JsonFormat();
String json = mapper.write(input, type, format);
var fromJson = mapper.read(json, type, format);
```

A mapper instance owns its reusable codec graph. Configure custom `codec`, `defaultConverter`, `collectionFactory` and `mapFactory` through `StorageMapper.builder()`. Custom field implementations may use `@StorageAdapter` with an accessible codec constructor. Use explicit concrete types/factories for mutable collections; interface list/map defaults are immutable. Unbounded generic wildcards, arbitrary interfaces and unknown types require explicit codecs. Cyclic object graphs are rejected; express shared identity by IDs or references.

Modern decoding is strict (no coercion or truncation). For reading known old values only, `StorageMapper.builder().legacyInput().build()` enables bounded legacy conversions, including exact numeric strings and legacy enum labels. `readLegacyEnvelope` explicitly reads v3 `v`/`list` wrappers; do not relax a modern schema or infer wrappers from arbitrary application fields.

## Query and mutation

Fields supply typed predicates. Queries compose equality, comparisons, IN, contains, existence, null, text match, AND/OR/NOT. Sort order is deterministic with primary-ID tie breaking. Updates can set/unset, increment, add/remove array values and explicitly traverse nested object paths; they validate the complete candidate before commit.

```java
var query = StorageQuery.where(AccountStorageCodec.FIELD_money.gte(50))
    .orderBy(AccountStorageCodec.FIELD_money, StorageQuery.Direction.DESC)
    .page(20, 0);

var page = repository.query(query);
var next = page.nextCursor();
```

Declare useful indexes and check actual query plans instead of assuming that every predicate is translated into native SQL or MongoDB. See [Storage Engines and Transactions](Storage-Engines-and-Transactions) for the engine matrix, keyset pagination, uniqueness, transactions, batch operations and safe upgrades.

See [Storage Migration](Storage-Migration) before connecting existing v3 data.
