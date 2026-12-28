# Storage migration

Changing the URI of a v3.4 application to v4 does not automatically recover its records. The physical layouts, keys, revisions and alias indexes differ. Migration is a separate, bounded, explicit operator action.

## Select a reader

| Module | Source |
| --- | --- |
| storage-migration | Detached inventory, JSONL/Extended JSON, mappings, validated plan, insert-only execution, journal |
| storage-migration-jdbc | v3 class table with _id/json_data and optional class_StringNaming table |
| storage-migration-mongodb | v3 BSON and separate class-StringNaming index |
| storage-migration-valkey | Redis-compatible v3 key/index inventory with bounded SCAN/SSCAN |
| storage-migration-yaml | v3 per-class directory of .yml records; validates filenames, ids and extras |

Readers do not mutate source data. Stop source writers, or provide a consistent backup/snapshot. Do not assume multiple live Redis/SQL/Mongo structures can be read atomically without administrator action.

## Safe procedure

1. Export a native backup and verify you can restore it. Use the restored copy for reading.
2. Select the real v3 class/physical collection and alias inventory. Supply the explicit v4 schema and mappings. Unknown fields or discarded values need review; invalid types, duplicate IDs/aliases and unexpected alias remapping fail.
3. Build a plan. Review row count, dropped fields, source/target representation and SHA-256 fingerprint. This stage is read-only.
4. Open a fresh, empty v4 staging target. Call preflight. Apply only after review via the separate insert-only action.
5. Compare independent decoded values, counts, IDs, binary data and aliases. Retain the backup until the application cutover is verified.

Example (SQLite copy, v4 empty target). The source JDBC connection is read-only, and the schema and target come from your model:

```java
import me.blueslime.meteor.storage.migration.*;
import me.blueslime.meteor.storage.migration.jdbc.JdbcLegacySource;

var legacy = JdbcLegacySource.read(
    oldConnection,
    "Account",
    true, // Only if the physical v3 naming table exists
    MigrationLimits.DEFAULT
);
var mapping = new MigrationPlan.Mapping(
    java.util.Map.of("oldName", "name"),
    java.util.Map.of("avatar", LegacyValues::binaryBase64),
    java.util.Map.of("obsolete", "Reviewed obsolete field"),
    false
);
var plan = MigrationPlan.build(legacy, schema, mapping, MigrationLimits.DEFAULT);
System.out.println(plan.entries().size() + " " + plan.fingerprint());

var execution = new MigrationExecution(plan, target);
execution.preflight();
// Separate explicit administrative action:
// var receipt = execution.apply();
```

Use the `MigrationJournal.create(...)` overload for durable intent/acknowledgement evidence; a missing acknowledgement may still represent a committed write. Journal metadata can include IDs: restrict permissions. If a receipt is incomplete, reconcile rows and the journal with the plan before retrying. `rollback()` is conservative CAS compensation against the same live destination instance: it only removes acknowledged rows that still match their revision/data, never changed/uncertain or unrelated rows. Restore a verified backup or discard an isolated staging target after restart instead of replaying an unsafe deletion.

## Values and limits

- BSON Extended JSON exact integer/decimal types are preserved (including integers above 2^53). Special binary values, dates, ObjectId, regex or legacy cycle markers require explicit reviewed mappings.
- `LegacyValues.binaryBase64` supports the appropriate binary form, not arbitrary BSON subtypes.
- Mongo/Redis alias indexes must match the model's declared secondary identifiers; stale/orphan/conflicting indexes are errors, not guesses.
- Default migration bounds include 10,000 records, 100,000 aliases, 2 MiB per record and 64 MiB aggregate source/output. Large jobs need partitioning and independent uniqueness/completeness checks, not unbounded heap settings.
- `StorageMapper.builder().legacyInput().build()` is for explicit legacy conversion. Do not globally enable legacy coercion for modern production documents.

Run migration-reader and codec tests using disposable fixtures:

```bash
./mvnw -pl :storage-migration,:storage-migration-jdbc,:storage-migration-mongodb,:storage-migration-valkey,:storage-migration-yaml -am test
```

External tests require their dedicated fixture environment settings. See [Testing and Release](Testing-and-Release). Keep a v3 reader/fixture under its own classpath; do not install both v3 and v4 implementations of the same legacy classes into the new application.
