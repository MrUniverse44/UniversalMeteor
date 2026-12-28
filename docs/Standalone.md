# Standalone

The standalone host gives a regular JVM process the same foundation as a game plugin: lifecycle, isolated registry, a serial global lane, bounded virtual-thread I/O and CPU workers, events, timers and typed configuration. It never pretends there are world/entity threads or game ticks. A standalone application can add HTTP only when desired via [Standalone Javalin](Standalone-Javalin).

## Modules

- `standalone-core`: host, root-directory lease, bootstrap settings, context and managed features.
- `standalone-scheduler`, `standalone-events`: actual global/async dispatch and gated event ownership.
- `standalone-commands`: optional local console and command service.
- `standalone-extensions`: optional trusted JAR administration.
- `standalone-bundle`: convenience dependency POM, not an executable JAR.

## Minimal embedding

```java
import me.blueslime.meteor.core.api.MeteorIdentity;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.standalone.core.StandaloneHost;
import java.nio.file.Path;
import java.time.Duration;

public final class Main {
    public static void main(String[] args) throws Exception {
        var identity = MeteorIdentity.of("example:backend", "1.0.0");
        try (var host = StandaloneHost.builder(identity, Path.of("meteor-data")).build()) {
            host.start();
            try (var io = host.context().io().openScope(NamespacedKey.parse("example:jobs"))) {
                var job = io.submit(token -> {
                    token.checkpoint();
                    return "Ready";
                });
                System.out.println(job.await(Duration.ofSeconds(5)).orThrow());
            }
        }
    }
}
```

Keep the host open for your application's lifetime. The application owns start/close; call them on a control thread, not from a callback or host worker. A new activation requires a fresh host. Use `host.context()` for services, task executors and platform context.

## Configuration

The default host creates `meteor.yml` once if missing; it never overwrites a malformed configuration with defaults.

```yaml
runtime:
  io:
    parallelism: 16
    max-outstanding: 256
  cpu:
    parallelism: 8
    max-outstanding: 64
  scheduler:
    max-outstanding: 256
    max-per-scope: 64
  timers:
    max-scheduled: 256
  shutdown-timeout-ms: 5000
```

CPU defaults are capped by available processors. Bootstrap limits are fixed for one activation; restart to change them, or supply `StandaloneSettings` explicitly. The host holds a cooperating-process lease on its data directory; paths reject traversal and existing symlinks. Use `context.openConfiguration(id, relativePath, definition)` for application files, initialize explicitly, and read typed snapshots.

## Scheduling and features

```java
try (var scope = host.scheduler().openScope(NamespacedKey.parse("example:work"))) {
    var serial = scope.submit(ExecutionTarget.global(), token -> "serial lane");
    var async = scope.submit(ExecutionTarget.async(), token -> Thread.currentThread().isVirtual());
}
```

A host feature factory returns a fresh session and explicit feature dependencies. Prepare without admitting work during session creation; start activates resources. Quiesce seals and drains admitted callbacks, keeping dependencies alive. Close releases owned registrations after all features have quiesced, in reverse dependency order. If a close cannot establish physical retirement, fail explicitly and retain needed infrastructure rather than report a clean shutdown.

To opt into local commands and extensions:

```java
var host = StandaloneHost.builder(identity, Path.of("meteor-data"))
    .feature(StandaloneCommands.feature())
    .feature(StandaloneExtensions.feature(StandaloneCommands.ID))
    .build();

// Start before resolving features:
host.start();
var manager = host.services().require(StandaloneExtensionManager.class);
var installed = manager.install(
    NamespacedKey.parse("artifact:example"),
    Path.of("example.jar")
);
```

The manager installs explicit trusted paths relative to extensions/, not arbitrary JARs found on disk. Stage copies and persistent data are separate. See [Extensions](Extensions). `StandaloneConsole.run` takes a reader, writer, explicit local administrator/restricted source and timeout; it is not a remote shell. `:quit` or EOF returns control to your app.

## Runnable example in repository

Build the example classpath:

```bash
./mvnw -pl :standalone-commands -am clean verify
python3 tools/run-standalone.py --smoke
python3 tools/run-standalone.py --data-dir ./meteor-data
```

Use Windows `.\mvnw.cmd` and `py -3` equivalents. With the explicit sample local administrator, try `meteor-host status`, `meteor-host echo "Hello Meteor"`, `meteor-host extensions`, `:complete meteor-host` and `:quit`. No listener is exposed remotely. The script runs the source example on the built library classpath; it is not a prebuilt fat JAR.

During shutdown public event admission seals first, features quiesce in reverse order, schedulers/timers/workers drain, then feature registrations, configuration and the directory lease close. Unmanaged threads or retained classloader references remain the application's responsibility.
