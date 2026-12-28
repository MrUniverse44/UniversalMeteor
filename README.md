# UniversalMeteor

**A modular Java framework for Minecraft plugins, proxy networks and standalone applications.**

UniversalMeteor v4 is designed around explicit lifecycle ownership, bounded concurrency, typed storage, reusable declarative systems and independently selectable platform adapters. Use the modules your application actually needs rather than embedding an all-in-one runtime.

**Current development version:** `4.0.0-SNAPSHOT` · **Java 25** · Maven 3.9.12.

## Documentation

Start with the [developer Wiki home](docs/Home.md). The contents of `docs/` are ready to publish as individual GitHub Wiki pages. When the Wiki is published, visit [UniversalMeteor Wiki](https://github.com/MrUniverse44/UniversalMeteor/wiki).

- Installation and dependency management
- Lifecycle, services, tasks, events and configuration
- Storage, messaging and distributed state
- Standalone applications and [Javalin backends](docs/Standalone-Javalin.md)
- Minecraft platforms, commands, prepared status, gameplay and integrations
- [PixelMOTD architecture and configuration](docs/PixelMOTD-Architecture.md), migration and developer tooling

Executable example sources are in [examples/](examples/); generated module and dependency inventories are in [quality/module-catalog/](quality/module-catalog/). Original milestone reports are archived under [quality/release-history/](quality/release-history/) and are not current user-facing guides.

## Build from source

Install JDK 25 and run from this repository's root. On Unix-like systems, make the wrapper executable with `chmod +x mvnw` if needed.

```bash
./mvnw -B -ntp clean install
```

Build the default reactor plus the optional integrations, experimental platform SDK adapters and future/compute/compiler tooling:

```bash
./mvnw -B -ntp -Pintegrations,experimental,future clean install
```

On Windows, use `.\mvnw.cmd` in PowerShell or `mvnw.cmd` in Command Prompt. If using installed Maven, substitute `mvn` for the wrapper. Java 25 must be the JDK selected by Maven.

Build only one module and its reactor dependencies:

```bash
./mvnw -pl :standalone-javalin -am clean install
./mvnw -pl :storage-sqlite -am clean install
```

Use `verify` rather than `install` if you do not need to place artifacts in your local Maven repository. The build does not publish a public release.

## Use from a Java project

Import the BOM to align versions, then declare only the feature dependencies you use:

```xml
<dependencyManagement>
    <dependencies>
        <dependency>
            <groupId>me.blueslime.meteor</groupId>
            <artifactId>meteor-bom</artifactId>
            <version>4.0.0-SNAPSHOT</version>
            <type>pom</type>
            <scope>import</scope>
        </dependency>
    </dependencies>
</dependencyManagement>

<dependencies>
    <dependency>
        <groupId>me.blueslime.meteor</groupId>
        <artifactId>standalone-javalin</artifactId>
    </dependency>
</dependencies>
```

The coordinates above refer to the local development snapshot until a repository containing this version is explicitly published. A Maven bundle with `packaging=pom` is a dependency collection, not a runnable JAR. Native platform SDKs are normally provided by the server process. A standalone application's runtime dependencies are packaged with the application.

## Platform scope

The default reactor contains standalone, Bukkit/Spigot/Paper/Folia, BungeeCord and Velocity adapters. Sponge, Fabric, Forge, NeoForge and Hytale SDK integrations are opt-in experimental modules; their supported capabilities are not equivalent to full native server/client certification. The Hytale backend uses the official SDK and is distinct from the third-party Lineage proxy bridge. The latter remains source-only pending licensing and runtime compatibility review.

External database/broker tests require a configured environment. Compilation and automated contract tests do not prove end-to-end gameplay or client rendering on every server version.

## Contributing and license

See [CONTRIBUTING.md](CONTRIBUTING.md) and the [license and attribution guide](docs/License-and-Contributing.md).

UniversalMeteor is licensed under [Apache-2.0](LICENSE). Preserve the applicable [NOTICE](NOTICE) and license obligations when redistributing the project. Please give credit in dependent projects:

> This project uses [UniversalMeteor](https://github.com/MrUniverse44/UniversalMeteor), created by MrUniverse44 (BlueSlime).

Third-party dependencies remain subject to their own licenses. Review the rights and notices of contributed code and third-party artifacts before a public release.
