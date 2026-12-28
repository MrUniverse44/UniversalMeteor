# Services and lifecycle

## Stable identity

`core-api` defines platform-independent identifiers and versions:

```java
import me.blueslime.meteor.core.api.*;

var identity = MeteorIdentity.of("example:backend", "1.0.0");
var key = NamespacedKey.parse("example:accounts");
var child = key.child("cache");
boolean compatible = MeteorVersion.parse("4.0.0")
    .isAtLeast(MeteorVersion.parse("4.0.0-rc.1"));
```

Namespaced keys use lowercase validated namespace/path segments; they are not paths on disk. Build metadata participates in version identity but not semantic-version precedence.

## Container

Use `container-runtime` for an isolated `ServiceContainer`, and depend on `container-api` when you only need its contracts. Lookup is exact by Java class and optional identifier (no subtype search). An unnamed key and a named key are different contracts.

```java
import me.blueslime.meteor.container.api.*;
import me.blueslime.meteor.container.runtime.*;

interface Greeting {
    String message();
}

try (var container = new ServiceContainer()) {
    var key = ServiceKey.of(Greeting.class, "local");
    try (var registration = container.register(key, () -> "Hello")) {
        System.out.println(container.require(key).message());
    }
}
```

`find` returns `Optional`, `fetch` returns null for absence, and `require` fails explicitly. The handle removes only its own binding, not a subsequent replacement. It does **not** close the registered instance. Own that resource independently. Owner-based removal uses object identity; persistent registrations survive owner cleanup but not explicit removal or container close.

A consumer can receive dependencies with ordinary constructor injection; optional `@Implement` and `@Register` enable cached reflective or generated plans:

```java
import me.blueslime.meteor.implementation.data.Implement;

public final class GreetingService {
    private final Greeting greeting;

    @Implement
    public GreetingService(@Implement(identifier = "local") Greeting greeting) {
        this.greeting = greeting;
    }

    public String message() {
        return greeting.message();
    }
}
```

After registering `Greeting` under the named key, call `container.create(GreetingService.class)`. Constructor selection is deterministic; invalid signatures, ambiguous constructors and duplicate exports fail explicitly. Prefer a final field over field injection. Static/final field injection is rejected. See [Code Generation and IDE](Code-Generation-and-IDE).

Existing lookup is lock-free against an immutable published binding table. Updates structurally share unchanged buckets; `snapshot()` materializes a complete map on demand and is not for hot-key lookups. `getOrCreate` reserves a key, so independent keys may initialize concurrently, and callers requesting the same key share the result. Cross-thread wait cycles through the registry are detected, but external futures/locks can still deadlock. Factories should be short, not block on another executor, and own partial acquisition on failure.

The compatibility facade `Implements.globalContainer()` exists for v3 consumers, but new applications should avoid global service state.

## Lifecycle coordination

`core-lifecycle` orders dependencies before dependents on startup and reverses that order on shutdown. It validates duplicate IDs, missing dependencies and cycles before starting. Each component owns resources acquired during its start hook.

```java
import me.blueslime.meteor.core.api.*;
import me.blueslime.meteor.core.lifecycle.*;
import me.blueslime.meteor.container.runtime.ServiceContainer;

var identity = MeteorIdentity.of("example:backend", "1.0.0");
var registryId = NamespacedKey.parse("example:registry");
var workerId = NamespacedKey.parse("example:worker");

try (var coordinator = LifecycleCoordinator.builder(identity)
    .add(workerId, context -> {
        context.checkpoint();
        System.out.println("Dependent worker starting");
    }, registryId)
    .add(registryId, context -> {
        var registry = context.own("service registry", new ServiceContainer());
        context.own("greeting binding", registry.register(String.class, "Hello"));
    })
    .build()) {
    coordinator.start();
    var snapshot = coordinator.snapshot();
}
```

Resources owned with `context.own(name, closeable)` close in reverse acquisition order, after the component's stop hook. `context.defer` accepts cleanup actions. The context is valid inside the callback only. If a start hook enters and throws, its partial resources and all previously started dependencies are cleaned up in reverse order. Cleanup errors are aggregated. An activation cannot restart once stopped or failed; build a fresh coordinator.

Default lifecycle hooks run on the caller's thread. Components that do not access native-affinity services may explicitly opt into bounded parallel startup:

```java
var preparation = LifecycleComponent.of(
    NamespacedKey.parse("example:prepare"),
    context -> context.checkpoint()
).withParallelStart();

try (var lifecycle = LifecycleCoordinator.builder(identity)
    .parallelStartLimit(4)
    .add(preparation)
    .build()) {
    lifecycle.start();
}
```

All starts in a wave finish before dependents start or rollback begins. Stop remains deterministic. Timeouts and checkpoint/cancellation are cooperative; blocking drivers must have their own real timeouts. Avoid waiting on work that needs the calling platform thread. Lifecycle state is orchestration state, not a remote-service health monitor.

For a ready-made host which owns runtime services and callbacks, see [Standalone](Standalone), [Standalone Javalin](Standalone-Javalin) and [Minecraft Platforms](Minecraft-Platforms).
