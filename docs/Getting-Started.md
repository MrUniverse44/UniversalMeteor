# Getting started

## Requirements

- JDK 25, including `javac` (not just a JRE). Check `java -version` and `mvn -version` report the correct JDK.
- Maven 3.9.12 (or the repository's version-pinned Maven wrapper).
- Python 3.10+ for the optional repository validation scripts. IDE/compiler tool requirements differ; see [Code Generation and IDE](Code-Generation-and-IDE).

The v4 reactor compiles with `--release 25`. A client that runs on an earlier Java version may still connect to a compatible Minecraft server, but the process actually loading v4 libraries must use Java 25.

## Build and install the source

Check out the v4 source, not the old 3.4.0 master layout. On Linux/macOS, run `chmod +x mvnw` if the wrapper is not executable. Run these commands in the repository root:

```bash
./mvnw -B -ntp clean install
```

Windows:

```powershell
.\mvnw.cmd -B -ntp clean install
```

For optional modules:

```bash
./mvnw -B -ntp -Pintegrations,experimental,future clean install
```

- `integrations`: optional plugin integrations.
- `experimental`: non-default native SDK adapters.
- `future`: optional compiler tools and native compute/world generation. Some integrations (ViaVersion) also require this profile.

Build only a particular module and its reactor dependencies with `-pl :artifactId -am`. For example:

```bash
./mvnw -pl :storage-sqlite -am clean install
./mvnw -Pintegrations -pl :bukkit-packetevents-status -am clean install
./mvnw -Pexperimental -pl :hytale-backend -am clean install
```

Use `verify` rather than `install` when only testing the checkout. `install` publishes the artifacts to your local Maven cache so a separate consumer can resolve them. Neither command deploys to a public repository. Do not assume a snapshot is available from Maven Central.

## Maven consumer

Use the BOM to manage versions without inheriting Meteor's build parent. For example, this standalone persistence application uses SQLite and no other storage engine:

```xml
<properties>
    <maven.compiler.release>25</maven.compiler.release>
    <project.build.sourceEncoding>UTF-8</project.build.sourceEncoding>
    <meteor.version>4.0.0-SNAPSHOT</meteor.version>
</properties>

<dependencyManagement>
    <dependencies>
        <dependency>
            <groupId>me.blueslime.meteor</groupId>
            <artifactId>meteor-bom</artifactId>
            <version>${meteor.version}</version>
            <type>pom</type>
            <scope>import</scope>
        </dependency>
    </dependencies>
</dependencyManagement>

<dependencies>
    <dependency>
        <groupId>me.blueslime.meteor</groupId>
        <artifactId>storage-sqlite</artifactId>
    </dependency>
</dependencies>
```

Pin a modern Maven Compiler Plugin (the repository uses `3.14.0`) in your application build. Add additional direct dependencies when you import their public types; do not depend on another module's incidental transitive dependency. In Maven, omitted scope means `compile`. That is intentional for a feature that the library must actually run.

For Gradle Kotlin DSL:

```kotlin
plugins { java }
java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(25))
    }
}
repositories { mavenLocal(); mavenCentral() }
dependencies {
    implementation(platform("me.blueslime.meteor:meteor-bom:4.0.0-SNAPSHOT"))
    implementation("me.blueslime.meteor:storage-sqlite")
}
```

Maven/Gradle also need the repository of the selected native SDK, where relevant. The local install builds Meteor, not the target server itself.

## Select scopes intentionally

| Scope | Use |
| --- | --- |
| Compile (default) | Meteor library code and native-independent dependencies your application actually uses |
| Provided / Gradle compileOnly | Host-provided server API, or a required plugin API that is installed separately at runtime |
| Runtime | JDBC driver/provider that is used at execution but not directly referenced by application Java |
| Test | JUnit, testkit, mocks and test-only runtime |
| Annotation processor path | `container-processor`, `storage-processor`, `extensions-processor`, `commands-processor`; not runtime dependencies |

If you are packaging a standalone application, all required runtime modules and third-party runtime libraries must be on its classpath. If you are packaging a game plugin, conform to the host's provided APIs and plugin lifecycle. Do not shade the server SDK, nor relocate types that you exchange with the server's own API.

Convenience bundles such as `paper-bundle` and `storage-all` have packaging `pom`: declare `<type>pom</type>`. They are not fat JARs or executable plugins, and they import significantly more capabilities than a single leaf module.

## First application

For a normal process see [Standalone](Standalone). For HTTP endpoints see [Standalone Javalin](Standalone-Javalin). For Minecraft see [Minecraft Platforms](Minecraft-Platforms). The repository's `examples/` includes executable examples, and `quality/meteor-examples` contains a testable consumer module.

If Maven says a Meteor artifact is missing, install the matching source version or its selected profile first. If an SDK artifact cannot resolve, check the respective platform's repository, supported version and network access. See [Testing and Release](Testing-and-Release).

[Inicio rápido en español](Inicio-Rapido-ES).
