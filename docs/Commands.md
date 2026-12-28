# Commands

The neutral command runtime is the execution authority. A native adapter maps input, permissions, completions and replies onto the host. Add `commands-api`, `commands-runtime` and your selected platform command adapter. Structured annotations, Brigadier translation and player-specific arguments are separate optional artifacts.

## Command tree DSL

```java
import me.blueslime.meteor.commands.api.*;
import me.blueslime.meteor.core.api.NamespacedKey;

var count = ArgumentKey.of("count", Integer.class);
var note = ArgumentKey.of("note", String.class);

var notify = CommandNode.literal("notify")
    .aliases("n")
    .permission("example.notify")
    .sources(CommandSource.Kind.PLAYER, CommandSource.Kind.CONSOLE)
    .executes(CommandExecution.source(), context -> {
        context.cancellation().checkpoint();
        int amount = context.argument(count);
        var details = context.optional(note).orElse("No note");
        return CommandResult.success("Queued " + amount + ": " + details);
    }, Argument.required(count, ArgumentTypes.integer(1, 100)),
       Argument.greedy(note, false))
    .build();

var root = CommandNode.literal("example")
    .aliases("ex")
    .permission("example.use")
    .child(notify)
    .build();

var definition = new CommandDefinition(
    NamespacedKey.parse("example:admin"), root
);
var scope = commands.openScope(NamespacedKey.parse("example:service"));
var registration = scope.register(definition);
```

Import the `me.blueslime.meteor.commands.api` contracts and appropriate subpackages; resolve `CommandService` from the selected host. Example input: `/example notify 5 Hello world`, or `/example:admin notify 5`. Route bindings are collision-safe, namespaced IDs stay explicit, and closing a registration withdraws only that registration.

Every permission/source restriction along the root-to-leaf path must pass. Source adapters decide permissions; there is no invented operator bypass. Child literals take precedence even if denied. Optional arguments are trailing and greedy arguments must be final. Built-in types include String, bounded integer/long/double, boolean, UUID and enum. Custom parsers/suggestions must be bounded, thread-safe and fast: no DB or native mutation during completion. Suggestions expose UTF-16 replacement ranges, quoting and tooltips where supported.

| Execution policy | Use |
| --- | --- |
| caller() | Explicit caller affinity, no guessed game thread |
| source() | Exact source target, especially native entity-lane commands |
| async() | Host asynchronous work, only when permission/data contract allows |
| target(...) / dynamic(...) | Explicit or typed argument-resolved target |

Callbacks revalidate permissions on destination affinity immediately before execution. A missing or unsupported target is an explicit failure. Delivery of neutral results occurs via the native adapter.

## Annotated commands

Add `commands-annotations` and optionally `commands-processor` on the compiler path. MethodHandles are linked at registration; supported APT-generated companions can invoke accessible methods directly. No per-command reflection scans.

```java
import me.blueslime.meteor.commands.annotations.*;
import me.blueslime.meteor.commands.api.CommandSource;
import java.util.Optional;

@Command(namespace = "example", value = "tools", aliases = "t",
    permissions = "example.tools", children = Echo.class)
final class Tools {
    @Executor(Executor.Lane.SOURCE)
    String run(@Name("count") int count,
               @Name("label") Optional<String> label) {
        return count + ": " + label.orElse("default");
    }
}

@Subcommand(value = "echo", aliases = "e")
final class Echo {
    @Executor
    String echo(@CommandSender CommandSource sender,
                @Greedy @Name("text") String text) {
        return sender.identity() + ": " + text;
    }
}
```

```java
var compiler = new AnnotatedCommands(ArgumentRegistry.standard());
var registration = compiler.register(scope, Tools.class);
```

Explicitly register custom argument types/providers and factories when needed. `@UseType`, `@Suggestion`, `@Suggestions` customize types and suggestions. `minecraft-players-commands` supplies session/player arguments over detached snapshots and an optional explicit offline index; no native/DB lookup on completion.

## Native registration and Brigadier

`commands-brigadier` translates neutral metadata into Mojang Brigadier trees. Native Boolean, numeric and string arguments use supported types; a custom type's neutral parser still validates it. Do not invent custom wire serializers.

| Platform | Registration |
| --- | --- |
| Paper | LifecycleEvents.COMMANDS real native Brigadier registration; later routes remain available through stable /meteor gateway |
| Folia | Paper Brigadier with real source-affinity validation; permission checks never call Bukkit outside owning lanes |
| Spigot / Bukkit | Declared plugin.yml roots or validated dynamic command-map binding when available; stable gateway fallback |
| Commodore (optional) | Spigot Brigadier syntax hints; no promised public removal API for the static tree |
| Velocity | Native BrigadierCommand with dynamic CommandMeta and generation fencing |
| BungeeCord | Native Command/TabExecutor; no invented Brigadier |
| Hytale | Official /meteor gateway over neutral routes, not Minecraft Brigadier |
| Standalone | Local trusted/restricted console |

Collisions never overwrite foreign commands silently. Native tree tokens are tied to the registration generation, so stale trees cannot invoke a new implementation under a reused ID. For a reloadable extension open an adopted scope via `ExtensionCommands.open(session, commands)` when activated, and retire it before unload. See [Extensions](Extensions).
