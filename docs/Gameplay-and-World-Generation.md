# Gameplay and world generation

The former Extra Services capabilities are independent modules. Import only the selected features, not the complete gameplay stack.

## Presentation contracts

| Modules | Purpose |
| --- | --- |
| minecraft-items-api, bukkit-items | Detached ItemDefinition/ItemOptions, actual Bukkit ItemStack creation |
| minecraft-ui-api, bukkit-menus, bukkit-ui-common | MenuDefinition/MenuClick, exact UI sessions, managed click/animation rules |
| bukkit-inventories, bukkit-interactions | Managed layouts, safe restoration, owned interaction routing |
| minecraft-scoreboards-api, minecraft-scoreboards-catalog, minecraft-scoreboards-runtime | Detached SidebarFrame, locale/priority selection and bounded refresh loop |
| bukkit-scoreboards | Classic native scoreboard renderer |
| bukkit-language | Configured localized messages |
| minecraft-skins-api/codec/runtime, bukkit-skins | Texture contract/validation, cached lookup and native head rendering |
| bukkit-execution, bukkit-conditions, bukkit-actions | Affinity-aware action context and explicit native factories |
| bukkit-gameplay-config | Strict optional legacy menu/sidebar config import |
| minecraft-virtual-entities-api / bukkit-packetevents-entities | Detached virtual entity definitions and optional packet transport |

Neutral item/menu/sidebar contracts contain no SDK objects; actual Bukkit inventory stacks/profile data exist only at the native boundary. Selection and pure rendering can run separately, but real world/player operations must use their exact lane. `BukkitGameplay.feature(plugin, settings)` composes classic Bukkit gameplay alongside its local player feature. Add separate packet/skinning features only when the consuming host needs them. PacketEvents and native scoreboard renderers should not fight over the same slot.

## Inventories, menus and interactions

Managed items carry identity/session markers. A click must match the active menu holder and generation; retired targets must not affect the successor session. Treat native event attempts as untrusted input. Validate action conditions and permissions before applying effects.

`PlayerInventories.ReplacementPolicy` offers conservative SKIP/REJECT, and explicit RELOCATE only when the original can be copied to a free storage slot in the player's persistent backpack before replacement. Restoration checks that the copy/target still match; it never overwrites a player-modified item. Capacity or changed state fails safely. This is not external crash-atomic escrow; no general API makes native inventory and persistence files one transaction.

Skin lookups should use a bounded `CachedSkinService` with explicit trusted providers and timeouts. Fetch outside the native lane; create/update native item only with the prepared texture. `SkinHeadArt` consumes already fetched validated PNG data, not network calls from rendering.

## Particles, packet entities, actions

With the installed, initialized PacketEvents dependency, choose `PacketVisualFeature` and extend your action compiler with registered `PacketActions` factories. They validate typed attributes, target audiences, limits and logical generations before producing native packets. Use prepared static geometry and detached, recent location snapshots. Example:

```text
<spawn-packet-entity with-id=label type=TEXT_DISPLAY text="&aHello" offset-x-y-z="0;2;0" ttl=8s>
<set-packet-entity with-id=label text="&eReady" scale=1.5 after=500ms>
<particle type=DUST_COLOR_TRANSITION red=25 green=200 blue=80 to-red=255 to-green=255 to-blue=255 shape=RING shape-radius=1.5 samples=24 dy=1 at=1s>
<play-effect name=ENDER_SIGNAL at=2s>
<destroy-packet-entity with-id=label at=4s>
<join>
```

Packet visuals support recorded entity types/materials, structured parameters and bounded geometries rather than arbitrary native packets/NBT. Virtual interaction notifications are session/world/rate checked but are not permission grants. Revalidate live authorization, location and session on owner thread before changing gameplay. A late alias operation never targets its replacement generation.

Sidebar catalog selection prioritizes locale/priority/ID against compiled frames. Supported legacy animations include rotation, writing, scroll/bounce with Unicode-safe styling. `SidebarRefreshLoop` publishes changed frames only, with bounded batches and session fencing, using a renderer port chosen by the host. Wait for retirement while its native scheduler remains active, and explicitly restore/hide the owned scoreboard.

## Folia

Classic Bukkit gameplay is not region-safe by default. Import `folia-gameplay` and mount `FoliaGameplay.feature(plugin, BukkitGameplay.Settings.safeDefaults())` on the correct host with Folia presence/port. Prepare shutdown using `FoliaGameplay.Preparation.prepareStop()` asynchronously before disabling while entity dispatch can still retire menus, layouts and callbacks. Never block an owning tick thread waiting for itself. Classic manager-based sidebars are not safe regional objects; select the packet port where compatible. Cross-region third-party operations require specific testing.

## Optional world generation / compute

The `future` profile exposes `compute-api`, `compute-java`, `compute-runtime`, `compute-rust-ffm`, `compute-worldgen`, and explicitly selected Bukkit world modules. The Java engine is the default reference; Rust is not automatically loaded. Native FFM requires an operator-built verified library and the Java runtime's native-access setting. Benchmark representative batches before selecting the engine; tiny batches may be faster in Java.

```java
import me.blueslime.meteor.compute.worldgen.*;
import me.blueslime.meteor.compute.java.JavaTerrainComputer;
import me.blueslime.meteor.bukkit.worldgen.BukkitTerrainGenerator;
import java.util.Optional;

var planner = new ChunkTerrainPlanner(
    new JavaTerrainComputer(),
    WorldTerrainProfile.overworld(),
    256
);
var generator = new BukkitTerrainGenerator(
    planner,
    BukkitTerrainGenerator.Palette.overworld(),
    BukkitTerrainGenerator.VanillaFeatures.none(),
    Optional.empty()
);
```

Use the generator only in an explicit native `WorldCreator` creation flow on a supported host. The planner returns a bounded deterministic 256-column terrain plan for chunk coordinates and seed; `ChunkPainter` writes the provided native ChunkData buffer in its callback, respects actual height bounds and does not access arbitrary chunks. Terrain/water/soil/biome bands are supported; vanilla caves, decorations, structures and mobs are separate options, off by default. No automatic modification of existing worlds or promise of vanilla equivalence. Use the engine for one compatible host/version, and retain the exact configuration/seed for reproducible generation. Retire all engine work before closing a borrowed native library. Live server and visual-client tests remain operator-specific.
