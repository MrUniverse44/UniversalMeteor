# Concurrency, events and logging

## I/O versus CPU

`core-concurrency` exposes two bounded executors. `TaskExecutor.io` uses virtual threads for blocking I/O; `TaskExecutor.cpu` uses a bounded platform-thread pool for CPU-heavy work. Neither is a game-server thread. Tune concurrency to the actual connection pool or workload, not to the number of virtual threads the JVM could create.

```java
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.core.concurrency.*;
import java.time.Duration;

try (var io = TaskExecutor.io("accounts",
        new TaskLimits(16, 64, Duration.ofSeconds(5)));
     var scope = io.openScope(NamespacedKey.parse("example:accounts"))) {
    TaskHandle<String> task = scope.submit(token -> {
        token.checkpoint();
        return "detached result";
    });

    String result = task.await(Duration.ofSeconds(2)).orThrow();
    System.out.println(result);
}
```

Await only on a control thread that is permitted to block. In application callbacks prefer `task.result()` (a CompletionStage of `TaskResult<T>`), map success, failure and cancellation explicitly, and hand native work back to the matching platform scheduler. Do not execute slow callbacks inline in the completion stage.

- Admission is non-blocking with explicit rejection at capacity. Outstanding = queued + dispatched, including cancelling work.
- `TaskScope` owns an activation's own jobs. Sealing one scope cannot cancel unrelated owners. `close` waits for physical retirement, not merely future cancellation.
- Cancellation sets a token and requests interruption of the current task. Await timeout is not cancellation. A cancelled task still occupies capacity until its body exits.
- Waiting for unfinished work from the same executor is rejected by checked wait APIs. Avoid cycles via arbitrary `join()` as well.
- Executor snapshots include accepted, rejected, queued, active and outcome counts. Use those metrics to tune limits.
- Shutdown cannot safely kill uncooperative native code. Respect a failed retirement and leave required resources open until that work exits.

## Events

Use `core-events` for local, typed polymorphic events:

```java
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.core.events.*;

record PlayerJoined(String username) implements Event {}

try (var bus = new EventBus();
     var subscription = bus.subscribe(
         PlayerJoined.class,
         NamespacedKey.parse("example:listener"),
         event -> System.out.println(event.username())
     )) {
    bus.publish(new PlayerJoined("Alex")).orThrow();
}
```

Listeners run in priority order, followed by registration order. Dispatch captures a cached immutable route. Closing the registration prevents unclaimed callbacks; it does not join a callback already entered. Concurrent publishers can run concurrently, and an ordinary `publish` runs on its caller, not automatically on a game thread.

`CancellableEvent` is synchronous and mutable. Cancelled events skip listeners unless their options explicitly receive cancelled events. Never concurrently publish the same mutable event. A background event must implement `AsyncEvent` and carry immutable, detached data:

```java
record RefreshComplete(int online) implements AsyncEvent {}

TaskHandle<DispatchReport> pending =
    bus.publishAsync(new RefreshComplete(120), taskScope);
```

One asynchronous dispatch is one admitted task, not an unbounded task per listener. Listener exceptions are included in the report; fail-fast policy stops further dispatch. Inspect `report.orThrow()` or the failures explicitly. Native SDK events are translated by adapters and must preserve native affinity.

## Timers and clocks

`core-time` separates timestamps from elapsed budgets:

```java
import me.blueslime.meteor.core.time.*;
import java.time.Duration;

TimeSource time = TimeSource.system();
var now = time.now();
Deadline deadline = time.deadline(Duration.ofSeconds(3));
Duration remaining = deadline.remaining();
```

For periodic asynchronous work, use a scope on a borrowed task executor:

```java
try (var io = TaskExecutor.io("refresh", TaskLimits.of(4, 32));
     var scheduler = new TimerScheduler("refresh", io, TimerLimits.of(128));
     var timers = scheduler.openScope(NamespacedKey.parse("example:refresh"))) {
    TimerHandle job = timers.repeat(
        Duration.ZERO,
        Duration.ofSeconds(5),
        RepeatMode.FIXED_RATE_SKIP_MISSED,
        token -> {
            token.checkpoint();
            return null;
        }
    );
    // Keep the scope alive while the application runs.
}
```

`FIXED_DELAY` waits from completion; `FIXED_RATE_SKIP_MISSED` keeps cadence without catch-up bursts. Neither overlaps the same registration. A rejection at firing or a body exception terminates that registration with failure; inspect the handle before choosing retry policy. The timer control thread only dispatches. Close timers before the executor they borrow. For game ticks, use native `PlatformScheduler` instead of wall-time timers.

## Logging

`core-logging` provides hierarchical immutable `MeteorLogger` values with JUL, SLF4J 2 or custom sinks. No global logger/provider is installed.

```java
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.core.logging.MeteorLogger;

var logger = MeteorLogger.jul(
    NamespacedKey.parse("example:http"),
    java.util.logging.Logger.getLogger("Example")
);
var requestLogger = logger.child("routes").with("route", "health");
requestLogger.info("Route ready");
requestLogger.debug(() -> "Expensive diagnostic when debug is enabled");
```

Pass contextual loggers explicitly between tasks; do not store secrets, authorization headers, raw tokens or unnecessary player data in log context. Sinks borrow the host's provider. No hidden logger queue or logger shutdown is performed.
