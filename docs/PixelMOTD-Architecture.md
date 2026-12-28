# PixelMOTD 10 architecture and configuration

PixelMOTD is a separate product built on UniversalMeteor. The Meteor reactor contains a smaller `quality/pixelmotd-reference` consumer demonstrating neutral status composition. The full PixelMOTD source and packaged plugins are maintained separately. This case study describes PixelMOTD 10.0.0-RC1, not a new stable release or a claim that all features are available on every platform.

## Why this architecture

A Minecraft status request is frequently repeated, may be sent by an anonymous player who is not logged in, and should be inexpensive even when many users refresh their server list. A status handler must not read YAML, call a database, contact other Minecraft servers, fetch skins, expand arbitrary native placeholders or compile text for every request.

PixelMOTD uses one immutable, prepared generation:

```mermaid
flowchart TD
    A[Configuration reload] --> B[Validate profiles and compile expressions]
    B --> C[CompiledCatalog]
    D[Player and backend directories] --> E[Background source refresh]
    F[Timers and optional integrations] --> E
    E --> G[Detached variable snapshot]
    C --> H[Render affected profiles]
    G --> H
    H --> I[PreparedCatalog and native protocol variants]
    I --> J[Atomically published generation]
    K[Native status ping] --> L[Select host, protocol and priority]
    J --> L
    L --> M[Apply prepared supported fields]
```

Configuration, external observations, text compilation and native representation preparation belong to the **control path**. A ping belongs to the **hot path**. Reload constructs and validates a candidate generation before publishing it. A rejected reload leaves the old generation live. Readers see a consistent snapshot, rather than a set of partially updated fields.

### Module boundaries

| Module family | Responsibility |
| --- | --- |
| `pixelmotd-api` | Neutral public models and contracts |
| `pixelmotd-config` | Configuration decoding, schema validation and profile definitions |
| `pixelmotd-core` | Compile profiles, expressions, match rules and weighted selection into reusable catalogs |
| `pixelmotd-runtime` | Manage refresh, source lifetimes, prepared snapshots, reload and diagnostics |
| `pixelmotd-sources` | Read detached player, backend and timer data |
| `pixelmotd-minecraft` and Minecraft runtime | Project neutral status into supported protocol/native representations |
| `pixelmotd-commands` | Admin commands and control-path validation |
| Platform adapters | Native lifecycle, status listeners, capabilities and thread affinity |
| Integration and distributed source modules | Optional producers/writers for installed SDKs and cluster data |
| `pixelmotd-migration`, CLI | Offline migration/preview tools. Not part of the status hot path |

A backend adapter, proxy adapter or native mod loader imports only the capabilities it needs. UniversalMeteor supplies reusable components such as service ownership, scheduler scopes, immutable player directories, platform commands, text compilation and network probing. PixelMOTD owns the product's schema, profile selection, projection and user-facing controls.

## Configuration example

Create a `config.yml` with schema version 2 and at least one unconditional fallback:

```yaml
schema-version: 2

motds:
  default:
    fallback: true
    lines:
      - "&#32D7FF&lPixel Server"
      - "&7Welcome! &a%online%&7/%max%"
    icon: server.png
    players:
      mode: show
      online: online
      max: max
      hover:
        - "&bPixel Server"
        - "&7Online: &a%online%"
  legacy:
    priority: 10
    match:
      protocol:
        max: 734
    lines:
      - "&a&lPixel Server"
      - "&7Welcome!"
```

Save a real 64×64 PNG as `icons/server.png` beside the configuration file. RGB syntax, legacy decorations, literal variables, typed expressions, gradients and conditional text can be compiled before publication. Additional profiles can match exact hostnames, explicitly configured subdomain wildcards, protocol ranges and boolean expressions. The highest matching priority wins. Equal-priority variants can use positive weights. The unconditional fallback is always available.

Dynamic inputs have typed defaults. A variable that is not referenced does not need periodic evaluation. External observations may have different polling and expiry intervals:

```yaml
variables:
  survival.online:
    type: number
    default: 0
    provider: network.survival.online
    refresh-ms: 2000
    stale-ms: 15000
```

The provider must be explicitly mounted and its target backend must be configured. `stale-ms` must not be shorter than the refresh interval. A missing, expired or failing source uses the defined fallback rather than inventing a live observation. A timer provider supplies scheduled/active/ended state, seconds and remaining text, updating in the background when referenced.

The true counts `%online%` and `%max%` differ from the announced/display counts. Configuring a different advertised number or protocol label does not change actual player capacity or protocol compatibility. Login-denial rules such as maintenance are configured independently of status presentation.

## How refresh and selection work

`CompiledCatalog` records validated match rules, dependency information and compiled templates. The runtime uses a source registry and Meteor tasks:

- Group endpoints by source and honor their own refresh cadence. Multiple variables reading the same endpoint can share a sample.
- Refresh expensive I/O with bounded Meteor I/O ownership; native-only SDK calls use an appropriate platform execution target. CPU preparation can use a separate bounded worker.
- Changes to detached player or backend directories can mark related sources dirty. Debounce bursts, retry with backoff, and keep timeouts and late results generation-aware.
- Render only affected profiles, prepare protocol-tier status objects, then publish the complete generation atomically.
- If data expires before a replacement generation can be prepared, select an already compiled default generation. No source work is started by a ping.

A handler extracts the available protocol and hostname, selects the existing candidate, applies its prepared fields and preserves unknown native information. It does not create asynchronous jobs or recompile the response to answer a ping. Limit data collection: a status hostname does not establish an authenticated player identity.

### Protocol capabilities

Native setters and protocol adapters do not support identical fields. The status API expresses preserve/set/remove policies, and projection occurs only where the adapter can safely represent them.

| Protocol tier | Projection |
| --- | --- |
| Unknown or below 735 | Legacy named color palette; no invented client protocol |
| 735+ | Exact RGB where supported |
| 773–774 | Object sprites and player-head components when supported |
| 775+ | Sprites where supported; use textual fallback instead of player heads |
| 779+ | Contact field on compatible adapters |

These tiers concern the status response, not the ability of a particular server to accept a client connection. Profiles can opt into fallback or reject unsupported fields. Preserve native secure-chat indicators, mod metadata and unfamiliar response fields. A server-list version label is not an authentication or compatibility mechanism.

## Platform distribution

For Minecraft Java plugins, the stable assembly targets Spigot, Paper, Folia, Velocity and BungeeCord/Waterfall. Use one platform-specific `-plugin.jar`, not the thin library or both standard/enhanced variants. The hosting JVM must run Java 25. Normal plugins do not require a second standalone UniversalMeteor server plugin when their Minecraft distribution already includes the necessary runtime.

Sponge, native Fabric/Forge/NeoForge and Hytale backend builds are additional platform-specific paths. Hytale uses its native global server-list presentation and does not pretend to supply Java Minecraft hover/protocol fields. There is no claim of an official Hytale proxy integration. Native loaders, SDK ABI checks and preflight runs are not the same as authenticated gameplay or graphical client verification.

Optional PacketEvents, ProtocolLib, PlaceholderAPI, ViaVersion, Geyser and distributed presence integrations have distinct contracts. Install compatible third-party plugins separately where required, select one status writer per platform and explicitly enable the desired integration. A PlaceholderAPI expansion may run only on a verified native affinity. Geyser offers separate Bedrock publication, not a fabricated Java ping response. Distributed sources consume existing host-owned presence services rather than opening arbitrary broker links on demand.

The current PixelMOTD bStats integration initializes the supported native SDK at startup and retires it at shutdown. It operates independently of status requests. Bukkit-compatible, BungeeCord/Waterfall, Velocity, Sponge and Hytale backend distributions use their respective configured project IDs. Server owners can use the SDK's opt-out configuration. Native Fabric, Forge and NeoForge do not use fake Bukkit metrics when the official SDK is absent.

## Administration and migration

Typical console commands are `pmotd validate`, `pmotd reload`, `pmotd preview play.example.com 773` and `pmotd stats`. A preview or validation should not publish changes. Correct invalid configuration before retrying a reload. Integrations or backend topology changes can require a restart.

The offline CLI can validate a file and preview a protocol-specific representation without a game server:

```bash
java -jar pixelmotd-cli-10.0.0-RC1-all.jar validate config.yml
java -jar pixelmotd-cli-10.0.0-RC1-all.jar preview config.yml --protocol 773 --var online=7 --var max=100 --wire auto
```

An offline preview validates data and projection rather than proving what a real client draws. The optional migration tool converts a copy of PixelMOTD 9.5 settings to schema 2, reports unsupported features and refuses overwrites. Review diagnostics and manually resolve unsupported conditions, legacy layout differences, icons or permission rules before deploying.

## Lessons for other Meteor consumers

The same pattern applies to any high-frequency view or response:

1. Keep rendering, parsing, and native capability detection out of the frequent callback.
2. Prepare immutable, bounded data structures.
3. Schedule expensive work in owned scopes with explicit lane, timeout and backpressure.
4. Publish complete revisions atomically and reject stale updates.
5. Test with the native platform and realistic requests, not only isolated microbenchmarks.

The Meteor [PixelMOTD integration reference](PixelMOTD-Integration) provides a smaller runnable example of the framework-side composition. This case study concerns architecture and supported behavior; the software and its own distribution terms remain separate from the UniversalMeteor license.

[Home](Home) · [Minecraft Status and Networking](Minecraft-Status-and-Networking)
