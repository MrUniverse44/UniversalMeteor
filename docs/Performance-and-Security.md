# Performance and security

Meteor favors explicit bounded resources and prepared immutable data rather than hidden caches, unsafe abstractions or per-request discovery.

## Build for the hot path

- Compile schema, expressions, command trees, codec plans and text at registration/reload time.
- Publish one coherent immutable snapshot. Use exact service keys for lookup rather than scanning a registry.
- Avoid I/O, file parsing, DB queries, network calls, native placeholder expansion and image decoding on ping or tick callbacks.
- Keep native player/world state on the lane that actually owns it. Use detached snapshots across threads; revalidate identity and authorization after asynchronous work.
- Refresh at a cadence matched to source changes. Bound capacity, coalesce duplicates and retain an explicit fallback when stale or unknown.
- Use virtual threads for blocking I/O but respect remote connection-pool capacity. Use bounded CPU workers for expensive pure computations rather than overusing virtual threads or game ticks.
- Prefer driver-native query plans and useful selected indexes. Large scans must fail explicitly rather than silently exhaust memory; indexing has a measurable write/storage cost.

## Measure before claiming improvements

Run comparable JMH workloads and real protocol exercises. Use warmup, enough forks/samples, fixed fixture versions/limits and the same output/features. Track allocation, median/tail latency, throughput, saturation/rejection and response bytes. Do not interpret a single microbenchmark as general server TPS or latency. Historical evidence and scripts live in `quality/release-history/` and `tools/benchmarks/`.

## Secure boundaries

- Only trusted JARs, codecs, factory implementations, native callbacks and administrative scripts may run in the process. Classloader routing is not a malicious-code sandbox.
- Do not expose production credentials in config examples, logs, URLs, source or fixtures. Set actual socket/driver deadlines, TLS and private access policy.
- Validate sizes/types/limits before parsing, decoding PNG, compiling templates or admitting remote work. Arbitrary Java object/class-name deserialization, SQL/BSON interpolation and raw packet injection are not safe configuration features.
- Authorize commands and distributed requests using exact current permission/connection identity. Use broker ACLs plus authenticated sender envelopes and allowed topics/endpoints for privileged actions.
- Preserve explicit distinctions: accepted vs executed, requested vs connected, fresh zero vs unknown, cancellation requested vs physically retired, conflict vs unknown commit.
- Make non-idempotent changes deduplicated in a business transaction. Unknown result is a reconciliation problem, not a reason to retry indefinitely with a new identity.

## Shutdown and recovery

First seal admission to callbacks and new tasks. Then withdraw owned registrations and cancel schedules, drain entered callbacks and running work, release features in reverse dependency order and finally close shared drivers/clients/loaders. Avoid closing a resource still required by physical work. If retirement is blocked, preserve state, report explicit blockage and arrange a safe retry/restart. No forced Java thread kill is provided.

For production deployment, establish backup and tested restore, explicit limits, observability and credential rotation. Validate the exact combination of server/SDK, Java, loader, optional plugins, drivers and native operating system.
