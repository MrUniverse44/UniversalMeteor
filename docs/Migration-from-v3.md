# Migration from v3.4.0

UniversalMeteor v4 is a modular redesign, not a binary replacement for every v3 artifact. The previous Maven coordinates used `3.4.0-UMR`. The v4 modules use `4.0.0-SNAPSHOT`; do not overwrite the old artifact in a shared repository or put v3 and v4 implementations of the same classes in one runtime classloader.

## Mapping by capability

| v3 capability | v4 migration target |
| --- | --- |
| implements / service registration | container-api/runtime, isolated ServiceContainer; legacy facade retained |
| color-api | text-api/compiler + renderer; meteor-v3-compat for selected legacy symbols |
| utilities | meteor-v3-compat selected helpers; new code should use explicit core services |
| ObjectMapper / StorageDatabase | storage-codec's StorageMapper, typed StorageRuntime and selected engine |
| StorageObject and annotations | storage-api plus optional compiler/codec |
| storage messenger | messaging runtime + selected transport, optional channels/typed legacy bridge |
| modules-base, modules-* | extensions API/loader/runtime and matching native bridge |
| platform-* and Spiper | neutral platform contracts and appropriate native host features |
| old commands and Brigadier | commands-api/runtime, annotations/processor, optional Brigadier/native adapter |
| Extra Services Paper | explicit actions, text, presentation, Bukkit/packet and other gameplay modules |

`meteor-v3-compat` is optional transitional glue, not a full old runtime. The legacy annotation/container classes have a canonical owner rather than duplicate definitions. Selected v4-only relocation POMs for implements, color-api and utilities are under `compatibility/meteor-v3-compat/relocations`; they are not new versions of the old published 3.4.0 binaries. Storage/extension/native APIs require explicit rewriting.

Some legacy color facades retain trusted config grammar and click/hover semantics. Do not feed untrusted chat or player-supplied placeholder values into markup parsing. Native style may be visually equivalent without identical section-code byte sequences.

## Recommended migration sequence

1. Freeze old source, dependencies and configuration. Create a branch and reproducible v3 test build.
2. Inventory direct and transitive modules actually used; add only equivalent v4 artifacts through its BOM.
3. Replace bootstrap and ownership first. Inject dependencies, use exact registration handles and lifecycle scopes.
4. Move tasks and listeners to bounded scoped execution. Remove static executors and blocking game-thread I/O.
5. Replace persistence types and physical data migration separately; compare old/new detached data and verify backups. See [Storage Migration](Storage-Migration).
6. Rebuild command routes, text/actions and configuration from explicit contracts. Do not copy old YAML/DSL blindly; unsupported rules require a decision.
7. Migrate distributed wire messages with versioned topics, explicit codecs, stable IDs and broker namespaces. Never dynamically load a class named by a remote message.
8. Build the actual target deployment and test server/client behavior, initial start, failed reload, concurrent requests, reconnect and clean shutdown.

Use an isolated staging environment with no production credentials for verification. Keep old binaries and old physical data backups separately; rollback is an operator process, not pointing an old runtime at a new storage schema.

## Compatibility tests and evidence

The repository retains the old source-level mappings, ABI checks and migration TSVs in `quality/release-history/`. These are historical engineering evidence, not a blanket guarantee for every v3 consumer. Modern source-level APIs and native target verification are authoritative.
