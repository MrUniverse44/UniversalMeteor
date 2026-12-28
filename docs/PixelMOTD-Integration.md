# PixelMOTD integration

PixelMOTD is a separate status-plugin consumer of UniversalMeteor, not the framework itself. This page describes how to build a high-performance status plugin from Meteor services, using PixelMOTD as a concrete architecture example.

## Pick the smallest pipeline

For a basic status plugin, select a host's status adapter, `minecraft-status-api/runtime`, `text-compiler` and optional YAML/configuration feature. For actual player counts include the local roster, and add network presence/probes only if your deployment needs them. No storage database or messaging broker is needed for a local MOTD. Avoid mounting both a native and PacketEvents status adapter at the same time.

```mermaid
flowchart LR
    A[YAML load / reload] --> B[Validate and compile rule catalog]
    C[Detached roster] --> D[Bounded background refresh]
    E[Optional broker / probes] --> D
    F[Placeholder cache] --> D
    B --> D
    D --> G[Prepare native reply fields]
    G --> H[Atomic immutable generation]
    H --> I[Native ping handler: select and apply]
```

### 1. Compile and preload

Treat MOTD definitions as configuration, not hot-path inputs. Parse YAML, compile text/placeholder expressions, validate known tokens, compile exact/wildcard host and protocol rules, validate icons, and build fallback. Publish only a completed valid generation. If reload is rejected, keep previous good data. Choose priority, deterministic ties and explicit unsupported-field policy.

### 2. Refresh detached dynamic values

Player counts/roster, network observations, locale, calendar events and expansion values change on different cadences. Use separate bounded scopes and cache-only reads. Resolve PlaceholderAPI only on the permitted native affinity and do not invoke it from ping handlers. Broker-derived presence must distinguish fresh known zero from stale/unknown. Refresh only profiles affected by the changed sources; coalesce rapid dirty notifications.

### 3. Project native fields once

Prepare and validate description, icon, player sample/visibility, version label and optional modern components before publication. Render legacy or RGB-safe tiers based on known protocol capabilities. Never fake native support: version label override is not protocol translation, a hidden selected field differs from zero, and some hosts expose only global rather than per-request status. Preserve unknown native fields where an adapter supports that contract.

### 4. Keep ping read-only

Read one immutable prepared snapshot, select rule from available metadata, and apply already built fields. No disk, YAML parsing, placeholder calls, database, probes, PNG decode or blocking locks in the ping callback. Do not schedule a later asynchronous mutation of an already returned response. The adapter's correct preparation thread must build any native state that cannot be constructed safely off-thread.

### 5. Reload and retire

Seal refresh work, retire native listeners/scopes, preserve owned resources while callbacks are active, and close dependencies after they retire. Reload builds a candidate generation before atomic swap and never exposes half-built rules. Compare native ping output before/after reload under the exact host API.

## Executable Meteor reference

The repository's `quality/pixelmotd-reference` is an independently testable neutral reference consumer. It combines compiled YAML/status rules, detached roster/presence and cache-based status generation. Additional source examples are under `examples/minecraft/MinecraftStatusExample.java`. The status reference is **not PixelMOTD 10's complete plugin or its configuration schema**.

The independent PixelMOTD project uses this approach for compiled, precached MOTDs and optional integration adapters; its released capabilities, operator config names, bStats settings, version numbers, native clients and deployment classifiers belong to that project's own documentation. Do not infer that Meteor itself includes all PixelMOTD platform integrations.

## Validation checklist

- Test real status response description (RGB and legacy fallback), sample/counts, max, icon and optional modern fields.
- Test an invalid reload against a last known good response.
- Test empty, stale and fresh zero-player cases and retired sessions.
- Test concurrent requests under an actual server/proxy runtime, not just the SDK compile.
- Measure allocations and p50/p95/p99 on a comparable workload; response size and selection microbenchmarks are not universal server-performance claims.

See [Minecraft Status and Networking](Minecraft-Status-and-Networking), [Configuration and Serialization](Configuration-and-Serialization), [Declarative Text and Actions](Declarative-Text-and-Actions) and [Messaging and Distributed Presence](Messaging-and-Distributed-Presence).

For a detailed case study of the full PixelMOTD product, see [PixelMOTD 10 architecture and configuration](PixelMOTD-Architecture).
