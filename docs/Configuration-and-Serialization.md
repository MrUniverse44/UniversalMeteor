# Configuration and serialization

Use `serialization-api` for the immutable `DataValue` tree and typed codecs, `serialization-json` for JSON, and `configuration-api` / `configuration-runtime` for typed file-backed or custom-source configuration. Select `configuration-yaml` only if YAML is needed. These modules do not pull in a database or game SDK.

## Format-neutral data

```java
import me.blueslime.meteor.serialization.api.*;
import me.blueslime.meteor.serialization.json.JsonFormat;

var format = new JsonFormat();
var data = format.decodeObject("""
    {"maxPlayers":128,"enabled":true,"lines":["Welcome","Meteor"]}
    """);
int maximum = Codecs.INT.decode(data.get("maxPlayers").orElseThrow());
String encoded = format.encode(data);

record ServerName(String value) {}
Codec<ServerName> serverName = Codecs.STRING.xmap(ServerName::new, ServerName::value);
```

Trees expose immutable object/array values. Absent keys differ from explicit null. Integers are exact and decimals reject non-finite values. Built-in scalar, enum, optional, list/map and UUID codecs are typed. No reflective class-name deserialization occurs. Default serialization limits include 4,000,000 UTF-16 units of input/output, depth 64, 100,000 values and bounded scalar/key lengths; choose stricter limits at an untrusted boundary. JSON rejects duplicate keys and trailing documents.

YAML uses an intentionally bounded scalar/mapping/sequence subset: `true` / `false` are booleans, `null` / `~` are null, decimal/hex/octal finite numbers are supported. `yes`, `on`, dates and similar strings are not silently coerced. Quote numeric-looking strings or mapping keys. Arbitrary tags, aliases/anchors, merge keys, duplicate keys and multiple documents are rejected.

## Typed configuration and atomic reload

```java
import me.blueslime.meteor.configuration.api.*;
import me.blueslime.meteor.configuration.runtime.*;
import me.blueslime.meteor.configuration.yaml.YamlFiles;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.serialization.api.Codecs;
import java.nio.file.Path;
import java.util.List;

public final class StatusConfig {
    public static final ConfigKey<Integer> MAX = ConfigKey.defaulted(
        "server.max-players", Codecs.INT, 100
    ).check(n -> n > 0, "Must be positive");

    public static final ConfigKey<List<String>> LINES = ConfigKey.defaulted(
        "motds", Codecs.list(Codecs.STRING), List.of("Welcome!")
    );

    public record Settings(int max, List<String> lines) {
        public Settings {
            lines = List.copyOf(lines);
        }
    }

    public static ConfigurationHandle<Settings> open(Path file) {
        var schema = ConfigurationSchema.of(MAX, LINES);
        var definition = new ConfigurationDefinition<>(schema,
            values -> new Settings(values.get(MAX), values.get(LINES)));
        return new ConfigurationHandle<>(
            NamespacedKey.parse("example:status"),
            YamlFiles.source(file),
            definition
        );
    }
}
```

Example file:

```yaml
server:
  max-players: 200
motds:
  - "Welcome!"
  - "Enjoy the game"
```

```java
try (var config = StatusConfig.open(Path.of("config.yml"))) {
    var result = config.initialize();
    if (!result.successful()) {
        throw new ConfigurationValidationException(result.issues());
    }
    var snapshot = config.snapshot();
    System.out.println(snapshot.value().max());
}
```

Declare keys once (they are identity tokens). `ConfigKey.defaulted` defaults absent keys only, not wrong types, explicit null or scalar ancestors. Required keys fail on absence. Unknown keys are preserved by default; a schema can reject them. `ConfigPath.of("literal.key")` addresses one literal key containing dots.

A `ConfigurationDefinition` compiles validated values into a user-defined immutable typed model. It is a good place to prepare rules or templates. Do not perform external side effects in the compiler.

| Operation | Meaning |
| --- | --- |
| initialize() | Load existing file, or create validated defaults without clobbering an existing file |
| reload() | Parse/verify/compile; rejected reload leaves the last good revision intact |
| replace(document) | Validate candidate before explicit atomic publication |
| update(editor) | Edit a snapshot via a synchronous cooperative writer under the handle lock |
| snapshot() | O(1) volatile snapshot read; no disk or parsing |
| reloadAsync(scope) | Use an existing bounded I/O task scope |

`APPLIED` publishes one revision, `UNCHANGED` retains identical revision, and `REJECTED` retains last good snapshot. Read the same snapshot within one logical operation. Optional `ConfigurationChanged` events identify revisions; they are not a substitute for the actual snapshot.

Use `YamlFiles.commentedSource(path)` when preserving per-key human comments on explicit changes. It is not a fully fidelity-preserving YAML editor. A plain reload never rewrites source files. JSON configuration uses `FileConfigurationSource` with `new JsonFormat(SerializationLimits.DEFAULT, true)`.

Default file source uses bounded UTF-8, same-directory temporary files, no-clobber creation and atomic replacement. Unsupported filesystem capabilities fail rather than falling back to unsafe overwrite. Cooperating writes through one handle are serialized, not cross-process transactions.

## Platform project settings

`platform-configuration` adds `ProjectConfigurations` as an optional host feature. Open a uniquely identified handle for a project-relative path, initialize it explicitly, and close via host lifecycle. `ConfigSection` offers detached convenience getters and copy-on-write set/remove for dynamic keys. `ProjectPaths` handles project-relative resources and no-clobber resource installation; it rejects escaping/traversal paths and existing symlinks, but is not a security sandbox against a malicious administrator. See [Standalone](Standalone) for bootstrap settings, and [PixelMOTD Integration](PixelMOTD-Integration) for a precompiled configuration consumer.
