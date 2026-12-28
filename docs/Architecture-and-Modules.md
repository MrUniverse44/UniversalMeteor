# Architecture and modules

UniversalMeteor's unit of reuse is the Maven artifact, not a global singleton. Add a contract and the implementation you use, then assemble them at your application's composition root. A host adapter translates neutral operations into platform-native ones; optional bridges remain outside the neutral layer.

## Choose by capability

| Requirement | Suggested artifacts |
| --- | --- |
| Namespaces, identities and semantic versions | `core-api` |
| Owned registries and dependency injection | `container-api`, `container-runtime` |
| Dependency-ordered activation | `core-lifecycle` |
| Bounded I/O/CPU, cancellation, timers and events | `core-concurrency`, `core-time`, `core-events` |
| Host-neutral logging | `core-logging` (bridge to your existing logging provider) |
| Immutable data, JSON, YAML configuration | `serialization-api`, `serialization-json`, `configuration-api`, `configuration-runtime`, `configuration-yaml` |
| Typed persistence | `storage-api`, `storage-codec`, `storage-runtime`, selected `storage-*` engine |
| Expressions, placeholders, text | `expressions-runtime`, `placeholders-runtime`, `text-compiler`, optional renderers/localization |
| Standalone process | `standalone-core`, optional `standalone-commands`, `standalone-extensions` |
| HTTP backend | `standalone-javalin` |
| Native game host | Selected platform `*-core` and matching scheduler/feature adapters |
| Local status | `minecraft-status-api`, `minecraft-status-runtime`, optional `minecraft-status-refresh` |
| Distributed messaging and presence | `messaging-runtime`, selected transport, `minecraft-network-messaging` and optional presence components |
| Runtime extension loading | `extensions-api`, `extensions-loader`, `extensions-runtime` |
| Compiler-only companions | `container-processor`, `storage-processor`, `commands-processor`, `extensions-processor` (processor path only) |
| Native/Rust compute or compiler AST tools | `future` profile, see [Code Generation and IDE](Code-Generation-and-IDE) and [Gameplay and World Generation](Gameplay-and-World-Generation) |

The exact module catalog from the POMs is maintained in the repository under `quality/module-catalog/`. `MODULES.tsv` gives artifact, path, packaging, profiles and direct dependency scopes; `EXTERNAL-DEPENDENCIES.tsv` lists managed third-party dependencies. They are generated via `python3 tools/generate-module-catalog.py`. See [Getting Started](Getting-Started) for dependency management.

## Ownership model

A registry binding is not ownership of the instance. Explicitly close its registration handle, and manage the resource itself with a lifecycle or scoped host feature. A task scope, command registration or extension generation represents one activation, not a global name. Work already admitted must retire before a native resource, driver or classloader is freed. Never simulate removal by setting a static reference to null.

## Runtime boundaries

- Use immutable values, keys and snapshots across threads. Convert live SDK objects at native affinity boundaries.
- Reusable service classes should depend on `ServiceResolver` or constructor-injected contracts, not on a global plugin.
- Configure capacity where work is admitted, and connect I/O clients explicitly. No module should start a database or broker connection merely by being present on the classpath.
- Build and test a separate consumer classpath, including the actual provided APIs. An artifact's presence in dependency management does not mean it is a default reactor module.
- Treat optional SDK/compute integrations as separately qualified components; do not expose them through core public signatures.

The root POM aggregates source modules. The parent manages build and dependency versions, and the BOM is for consumers. Bundles are convenience POMs. Platform plugin classifiers are deployment packages, distinct from the thin library artifacts. Compiler plugins are build-time only.
