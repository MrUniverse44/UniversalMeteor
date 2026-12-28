# UniversalMeteor v4

UniversalMeteor is a modular Java framework for building standalone applications and game-server plugins. It provides isolated services and lifecycle management, bounded execution, typed configuration and storage, command dispatch, messaging, and platform adapters. Applications opt into the capabilities they need rather than embedding a whole server stack.

**Current development coordinates:** `me.blueslime.meteor:…:4.0.0-SNAPSHOT`. This is the Java 25 v4 source line, not a claim that a public stable artifact is available.

## Start here

Spanish-speaking developers can use the [Spanish quickstart](Inicio-Rapido-ES).

- [Getting Started](Getting-Started): install from source, use the BOM, choose dependency scopes, and package your application.
- [Architecture and Modules](Architecture-and-Modules): understand the dependency direction and select only the pieces you need.
- [Services and Lifecycle](Services-and-Lifecycle): register, inject and own services.
- [Concurrency, Events and Logging](Concurrency-Events-and-Logging): virtual threads, bounded work, timers, event dispatch and logging.
- [Standalone](Standalone): embed the framework in a regular JVM process.
- [Standalone Javalin](Standalone-Javalin): build an HTTP backend on the standalone host.
- [Minecraft Platforms](Minecraft-Platforms): native adapters, scheduler affinity, installation and constraints.
- [Storage](Storage): codecs, engines, typed repositories, queries and changes.
- [License and Contributing](License-and-Contributing): use, attribution and pull requests.

## Practical architecture

```mermaid
flowchart TD
    APP[Your application or plugin] --> HOST[Selected host / adapter]
    HOST --> FOUNDATION[Core, lifecycle, container]
    APP --> FEATURES[Selected independent features]
    FEATURES --> FOUNDATION
    FEATURES --> DATA[Selected serialization / configuration / storage]
    FEATURES --> MESSAGING[Optional messaging transport]
    HOST --> NATIVE[Native server or HTTP APIs]
```

Each host or extension activation owns its scopes. Neutral APIs expose detached values, not live native game objects. Expensive parsing, serialization and I/O belong off request/ping callbacks. Published immutable snapshots make repeated reads cheap.

For a concrete status-service architecture, start with [Minecraft Status and Networking](Minecraft-Status-and-Networking) and [PixelMOTD Integration](PixelMOTD-Integration).

## Supported environments

The default reactor contains the standalone host, Bukkit/Spigot/Paper/Folia and BungeeCord/Velocity modules, plus neutral features, data, and messaging. Native SDK integrations, experimental platforms, and compiler/native compute tools have separate Maven profiles. SDK compilation is not proof of every server version or live client combination. See [Minecraft Platforms](Minecraft-Platforms), [Integrations and Experimental Platforms](Integrations-and-Experimental-Platforms), and [Testing and Release](Testing-and-Release) before deployment.

## Source

[UniversalMeteor on GitHub](https://github.com/MrUniverse44/UniversalMeteor). Please retain the project's attribution and applicable license notices when redistributing it.

For the separate product and its production configuration, see [PixelMOTD 10 architecture and configuration](PixelMOTD-Architecture).
