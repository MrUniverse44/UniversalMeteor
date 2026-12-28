# Declarative text and actions

Declarative modules compile trusted application configuration into bounded typed plans. They avoid evaluating arbitrary Java or scripting languages. Parse on load/reload, then use immutable templates with detached runtime values.

## Expressions and placeholders

- `expressions-api/runtime`: typed AST, exact decimals, booleans, strings, arithmetic/comparison, short-circuit logic and explicit pure functions. Unknown variables/functions or invalid types fail compilation.
- `placeholders-api/runtime`: typed/context-scoped cached values, TTL/stale fallback, coalesced refresh and bounded tasks. CALLER providers require their specific native affinity; ASYNC providers use owned I/O scopes. A cached read never calls a provider.
- `text-api`: immutable styled spans.
- `text-compiler`: reusable template compiler; literal placeholders `${placeholder.id}`, expressions `${= expression}`.
- `text-legacy`, `text-adventure`, `text-bungeecord`: render the same text into selected native representation.
- `text-localization`: validate and recompile all messages before atomic publication; fallback exact locale → language → configured default.

```java
import me.blueslime.meteor.expressions.api.*;
import me.blueslime.meteor.expressions.runtime.ExpressionRuntime;
import me.blueslime.meteor.placeholders.api.PlaceholderContext;
import me.blueslime.meteor.text.compiler.TextCompiler;
import me.blueslime.meteor.text.legacy.LegacyText;
import java.util.*;
import java.math.BigDecimal;

var schema = ExpressionSchema.standard(Map.of("online", Expression.Type.NUMBER));
var compiler = new TextCompiler();
var template = compiler.compile(
    "&aOnline: ${= online + 1} ${server.name}",
    schema,
    Set.of("server.name")
);
var text = template.render(
    (id, context) -> Optional.of("Lobby"),
    PlaceholderContext.empty(),
    ExpressionRuntime.standard(),
    Map.of("online", Expression.Value.of(BigDecimal.TEN))
);
String legacy = new LegacyText(true).render(text);
```

Legacy styling supports & and § color codes, six-digit RGB, legacy RGB forms and downsampling when RGB is disabled. Gradient compilation colors code points without splitting Unicode sequences. Interpolated text remains literal; provider values are not reinterpreted as commands or formatting. Use a cache only for values with defined scope, TTL and fallback.

## Actions

Choose `actions-api`, `actions-compiler`, `actions-runtime`, optionally `actions-animation`. Native actions are provided by host-specific factories (for example `bukkit-actions`); the core does not import a game SDK. Supply an ExpressionSchema, explicitly supported placeholder names, cache-only lookup and approved factory definitions.

Example syntax supported through Bukkit action factories (declare the variables/placeholders in the compilation schema):

```text
<message> &aHello, ${player_name}
<set-variable name=hits value="hits + 1">
<actionbar if="hits > 0" after=250ms> &e${=hits} hits
<title subtitle="&7Welcome" fade-in=5 stay=30 fade-out=5> &bMeteor
<play-sound name="minecraft:entity.player.levelup" volume=1 pitch=1>
<cooldown id=welcome duration=3s>
```

The parser supports bracket/angle headers, aliases, quoted attributes, confined @include, bounded repeat blocks, multiple commands and file/line diagnostics. A plan contains at most 4096 instructions; unknown attributes/actions and invalid typed conditions are rejected. Types and capabilities depend on registered factories. Do not assume all v3 syntax works.

- `at`: offset from action admission, later source instructions may proceed before the scheduled effect. `await-at` and `join` explicitly wait for timing or previously scheduled effects.
- `after`: relative delay after normal step completion; specialized packet set/destroy legacy forms have their documented relative preparation behavior.
- A time suffix `t` denotes 50 ms conversion, not a server tick clock. Native tick animations use the platform scheduler separately.
- Prepared effects resolve values when the program reaches that instruction, so earlier variable assignments are visible. Geometry/static data should be precompiled. Invocation-dependent parameters and conditions evaluate in the appropriate stage.
- Per-player bounded serial lanes are default; explicit execution options can select independent/custom lanes or coalescing/overflow for queued plans.
- `ActionContext` is one-use and carries detached player ID/session, permission, locale, location and variables. Capture on native affinity and revalidate live session/permissions before effect.
- Cancellation means the orchestration stops admitting work. Effects already sent cannot be undone. Keep the resource and loader alive until workers and asynchronous effect stages have physically retired.

See [Gameplay and World Generation](Gameplay-and-World-Generation) for packet visuals, items, menus and animations. Executable reference: `examples/gameplay/ActionPlanExample.java`.
