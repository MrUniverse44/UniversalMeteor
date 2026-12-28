# Testing and release

The v4 branch uses Java 25 and pinned Maven wrapper tooling. It is a development snapshot; this document explains how to verify a checkout and staging artifacts, not a claim of public release.

## Repository validation

On Linux/macOS:

```bash
python3 tools/verify-reactor.py
python3 tools/generate-module-catalog.py --check
python3 tools/verify-wiki.py
./mvnw -B -ntp clean verify
./mvnw -B -ntp -Pintegrations,experimental,future clean verify
```

On Windows use `py -3` and `.\mvnw.cmd`. The graph validator walks all profile combinations, checks managed versions and dependency/packaging boundaries. A graph test is necessary but does not replace actual compilation.

Use scopes and select specific suites:

```bash
./mvnw -pl :storage-runtime,:storage-sqlite -am test
./mvnw -Pintegrations -pl :bukkit-packetevents-status -am test
./mvnw -Pfuture -pl :container-javac,:storage-javac -am test
```

Repository tests include deterministic contracts, SDK binding fixtures, actual compiler-generation tests, independent consumer examples, local SQLite/YAML persistence and optional real external drivers/transports. The `quality/meteor-integration-tests` module uses Failsafe integration tests during verify; Surefire handles unit tests. Without external services, environment-gated tests may skip. Inspect XML reports and distinguish passed, failed and omitted cases.

### External fixture examples

```bash
export METEOR_TEST_VALKEY_PORT=16389
export METEOR_TEST_RABBITMQ_URI=amqp://guest:guest@127.0.0.1:15674/%2f
./mvnw -B -ntp -pl :meteor-integration-tests -am verify
```

Supply matching dedicated services and current test environment variables documented in the test sources. Never run fixtures against live user data. MongoDB replica-mode tests need a transaction-capable topology, not a mocked API. Drivers and broker-specific tests should be qualified against exact deployed versions. A SQLite in-memory test is not a durable production throughput benchmark.

## Packaging / publication

`mvn clean package` generates ordinary dependency JARs and configured native plugin classifiers; `install` also installs them to the local cache. Maven Shade runs in package, so it also runs with clean install. Do not deploy the thin artifact when its host expects an installable classifier.

The `publication` profile supports source/Javadoc artifacts and controlled staged verification. The build disables remote deployment by default. Explicitly review POM license metadata, archive notices, external SDK exclusions, class ownership and supported artifact coordinates before release. Do not infer that a local install publicly publishes artifacts. Verify a separate external consumer from the staged artifacts, not just reactor classes. `tools/verify-publication.py` checks local staging output; inspect script usage and profile options.

The user-facing version, target branch, README, module/dependency catalog and example dependency declarations should agree. Generate fresh catalogs from the POM after changes.

## Native certification

Report independently:

1. Source compiles against the selected SDK.
2. Native artifact passes archive/classpath checks.
3. A real matching server/proxy loads, processes requests and stops.
4. Connected real clients exhibit the intended behavior (rendering, game affinity, login/auth/protocol).
5. Performance is measured on the representative workload.

These levels are different. A mod loader discovery check or a server that stops at its EULA gate is not a runtime certification. Hytale requires the official SDK/runtime, operator-provided authorized assets and authentication; a proprietary SDK is not redistributed. The Lineage third-party adapter has a separate license and compatibility gate. Optional native/IDE/Rust tools require their own qualification. See [Integrations and Experimental Platforms](Integrations-and-Experimental-Platforms).

## Examples and historic evidence

Executable examples live in `examples/` and `quality/meteor-examples/`, the neutral status reference in `quality/pixelmotd-reference/`, JMH in `quality/meteor-benchmarks/`, and exact module/dependency catalogs in `quality/module-catalog/`. Historical design, migration and test reports in `quality/release-history/` retain original engineering context. They are not current end-user instructions; use the current Wiki and source contracts.
