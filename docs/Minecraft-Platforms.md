# Minecraft platforms

Minecraft adapters compose real server/proxy APIs with the same neutral service contracts. Choose the actual host, not the client's protocol version. Meteor v4 itself runs on Java 25.

| Host | Core / scheduler | Ready host plugin module |
| --- | --- | --- |
| Bukkit / Spigot | bukkit-core / bukkit-scheduler, spigot-core | spigot-adapter |
| Paper | paper-core / paper-scheduler | paper-adapter |
| Folia | folia-core / folia-scheduler | folia-adapter |
| BungeeCord / compatible derivatives | bungeecord-core / bungeecord-scheduler | bungeecord-extensions |
| Velocity | velocity-core / velocity-scheduler | velocity-extensions |

The ready host plugins compose common capabilities (player presence, status, transfer, commands, extensions as applicable). They do not override status until an explicit generation is published, initialize third-party APIs, configure a broker, or read arbitrary extension JARs.

## Install a host plugin

From the repository root:

```bash
./mvnw -pl :paper-adapter -am clean package
```

Deploy the classifier `platforms/minecraft/bukkit-family/paper/paper-adapter/target/paper-adapter-4.0.0-SNAPSHOT-plugin.jar` to the target server's plugins directory. Replace the chosen module for Spigot, Folia, BungeeCord or Velocity. In your checkout the executable classifier is identified by the `-plugin.jar` suffix. Thin ordinary JARs are for Maven library consumers only. Use one Meteor host composition per installation; do not combine its ready-made host with another embedding of the same runtime and native routes by accident.

Select a native API version from the checked POMs and use the corresponding server-provided dependency scope. Current mainstream SDK baseline includes Spigot/Paper 1.21.11-R0.1-SNAPSHOT, Velocity 3.3.0-SNAPSHOT and Bungee 1.21-R0.4. Compilation against one SDK does not qualify every other release; verify specific target combinations. Mod loaders and Hytale are documented separately in [Integrations and Experimental Platforms](Integrations-and-Experimental-Platforms).

## Scheduler and affinity

`platform-api`, `platform-events`, `platform-scheduler`, and `platform-runtime` provide neutral host descriptors, exact targets and managed feature ownership. A capability is explicit, not inferred from a platform label.

```java
import me.blueslime.meteor.platforms.api.scheduler.*;
import me.blueslime.meteor.core.api.NamespacedKey;

try (var scope = host.scheduler().openScope(NamespacedKey.parse("example:service"))) {
    var task = scope.submit(ExecutionTarget.async(), cancellation -> {
        cancellation.checkpoint();
        return "detached IO result";
    });

    var region = ExecutionTarget.Region.fromBlock(
        NamespacedKey.parse("minecraft:overworld"),
        -16,
        48
    );
    // On hosts advertising REGION and ticks:
    scope.schedule(region, ScheduleDelay.ticks(5), cancellation -> {
        cancellation.checkpoint();
        return null;
    });
}
```

| Target | Classic Bukkit/Paper/Spigot | Folia | Java proxies |
| --- | --- | --- | --- |
| GLOBAL | Native primary thread | Native global-region lane | Unsupported (no invented global game thread) |
| REGION | Owning primary thread, loaded region checked | Native region scheduler, chunk coordinates | Unsupported |
| ENTITY | Live object checked on owning primary thread | Native entity scheduler, current generation/retirement checked | Unsupported |
| ASYNC | Bounded Core virtual I/O by default | Bounded Core virtual I/O | Bounded async/explicit native async where supported |

Native positive delays are ticks, not wall-clock durations. Native zero-delay tasks are immediate when supported; unsupported target/delay is rejected. Standalone has distinct wall-time global/async scheduling. Never fall back from a region/entity task to a global thread. No scheduling request should implicitly load a missing chunk. Callback cancellation prevents queued entry, but running native code is not interrupted; resource retirement waits for it to exit.

## Host feature composition

When embedding a Meteor host in your own plugin, create the appropriate native builder, add explicit features, then start/close it from the host's required lifecycle lane. Resolve only services actually registered by those features. The platform module's real bootstrap classes (MeteorPaperPlugin, MeteorFoliaPlugin, MeteorVelocityPlugin and analogous adapters) are useful reference compositions.

Classic gameplay features use primary-thread Bukkit APIs. Regional gameplay is a separate `folia-gameplay` module and has a cooperative asynchronous preparation step before disabling while entity scheduling remains available; see [Gameplay and World Generation](Gameplay-and-World-Generation).

Native listener/command/extension registrations are scoped to an activation. On disable, withdraw and drain owned work before closing dependencies. If native shutdown makes a safe unload impossible, report the blockage and restart rather than closing a loader with running work.

## Native SDK adapters

Use [Commands](Commands) for permissions and Brigadier. See [Minecraft Status and Networking](Minecraft-Status-and-Networking) for detached roster/status/network and [PixelMOTD Integration](PixelMOTD-Integration) for a real application pattern. Select the native SDK only for the host that owns it, and do not embed its classes into the plugin.
