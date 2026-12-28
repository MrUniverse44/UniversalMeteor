# Integrations and experimental platforms

Optional capabilities require explicit artifacts, deployment configuration and a compatible installed SDK/plugin. They are not installed with a core Minecraft plugin or ordinary standalone host.

## Minecraft plugin integrations

| Artifact | Capability / requirement |
| --- | --- |
| bukkit-packetevents-core | Borrow already initialized PacketEvents API; never initialize or stop someone else's plugin |
| bukkit-packetevents-status | Prepared outgoing status projection; select instead of native ping adapter |
| bukkit-packetevents-entities | Session-bound virtual visual entities |
| bukkit-packetevents-scoreboards | Prepared packet sidebars |
| bukkit-packetevents-actions | Typed prepared visual effects/actions |
| bukkit-placeholderapi | Explicit provider for installed PlaceholderAPI; classic authorized thread only unless expansion has verified different affinity |
| bukkit-skinsrestorer | Optional trusted SkinsRestorer API 15 skin provider |
| bukkit-commodore | Brigadier hints for owned Spigot commands |
| bukkit-viaversion | Observation of negotiated client protocol, no protocol injection |

Build optional integration modules with the `integrations` profile, and combine `integrations,future` for ViaVersion. Native dependency versions are pinned in the parent; check actual selected API's own version and license before distribution. Declare corresponding hard/soft plugin dependencies when embedding, and ensure required plugins are present and initialized. If disabled or incompatible, do not mutate unrelated API state. Run all expansion I/O outside ping. SDKs belong to their host and must not be bundled/relocated.

ViaVersion requires its initialized major 5 API; `BukkitViaVersion.feature(plugin)` publishes `ViaProtocols`. Its observation verifies current connection identity; an unknown or retired session yields empty instead of returning guessed server protocol. Advertised supported protocol lists are not a certified client version matrix.

## Experimental native adapters

```bash
./mvnw -Pexperimental -pl :sponge-core,:hytale-backend -am clean install
```

| Meteor artifact | Pinned native contract | Implemented scope |
| --- | --- | --- |
| sponge-core | SpongeAPI 17.0.0 | Native lifecycle, sync global/tick and async scheduling, detached roster |
| fabric-core | Fabric Loader 0.18.6 | Explicit loader lifecycle, real loaded-mod metadata and bounded async tasks |
| forge-core | Forge FML / ForgeSPI | Explicit FML lifecycle, loaded-mod metadata and async |
| neoforge-core | FancyModLoader 10.0.37 | Explicit FML lifecycle, loaded-mod metadata and async |
| hytale-backend | Hytale Server SDK 0.8.3 | Native world/player affinity, detached roster/events/local state, command gateway and session-bound messaging/referrals |
| hytale-backend-plugin | Same official SDK | Installable native plugin classifier |
| hytale-proxy | Third-party Lineage API 0.4.0 | Source-only optional host integration; license review required |

Meteor's Fabric/Forge/NeoForge modules compile against loader/FML APIs and do not themselves build universal gameplay mods with mapped game classes. The consuming mod must use the appropriate native toolchain (Loom, ForgeGradle, NeoForge ModDevGradle etc.), lifecycle callbacks and packaging. Loader metadata is not proof that any gameplay API or server started successfully. Global, entity, region and native tick tasks are unsupported by these Meteor loader adapters.

Sponge composition uses `SpongeCore.builder(server, pluginContainer, dataDirectory, identity, meteorLogger, limits)` during native start. `SpongeCore.ROSTER` is read on the native game thread; async work remains detached. Do not invent a region scheduler.

## Hytale backend

Build the official backend plugin:

```bash
./mvnw -Pexperimental -pl :hytale-backend-plugin -am clean package
```

Use the matching `hytale-backend-plugin-4.0.0-SNAPSHOT-plugin.jar` and the official authorized Hytale installation with the pinned SDK and required assets/authentication. No proprietary SDK is shaded into Meteor. The minimal `HytaleCore.builder(...)` supplies world scheduling, while `fullBuilder(...)` includes player operations, status and commands. World targets are the **whole world's actual owning thread**, not Minecraft regions. Entity scheduling validates player/current world/session; positive native ticks and fictitious global targets are not supported. Use asynchronous Meteor scopes for detached work.

The native command gateway is `/meteor <route>`, not Minecraft Brigadier. `HytaleStatus` is local native observation, not a remote ping emulation. Referrals are off unless explicitly allowed. A `referrals.allowlist` file in the data directory can contain a validated host and port on each line, e.g.:

```text
lobby.example.com:5520
```

A referral accepted by the SDK is not proof that a remote connection succeeded. Only trusted endpoints should be listed. Never bypass authentication or include secrets in referral payloads.

## Hytale proxy boundary

No first-party Hytale proxy SDK is claimed. `hytale-proxy` is an adapter to third-party Lineage 0.4.0, not an independent proxy or a QUIC implementation. The adapter remains source-only pending AGPL-3.0 license/compatibility review. Do not distribute a shaded Lineage dependency or claim wire compatibility with Hytale Server 0.8.3. Grants and exact connection identity explicitly gate routing, messaging and command permissions; no authentication workarounds.

Official Hytale backend compilation and SDK contracts do not certify real assets/client/login compatibility. Similarly, Sponge/native loaders and optional ViaVersion/PacketEvents integrations must be tested under the actual runtime. See [Testing and Release](Testing-and-Release).
