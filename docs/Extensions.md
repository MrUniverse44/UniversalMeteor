# Extensions

Extensions are trusted JVM modules loaded into a host with explicit dependencies, package visibility and resource ownership. They are not a security sandbox. Use `extensions-api` with provided scope in a module and let the host select `extensions-loader`, `extensions-runtime` and the native extension bridge.

## Authoring

```java
package example.refresh;

import me.blueslime.meteor.extensions.api.*;
import me.blueslime.meteor.extensions.api.annotation.MeteorExtension;
import me.blueslime.meteor.core.time.RepeatMode;
import java.time.Duration;

@MeteorExtension(
    id = "example:refresh",
    version = "1.0.0",
    name = "Refresh",
    meteorVersions = "[4.0.0-SNAPSHOT,5.0.0)",
    reload = ReloadPolicy.HOT_RELOAD
)
public final class RefreshExtension implements Extension {
    @Override
    public void start(ExtensionContext context) {
        // Set up configuration and own services/resources here.
    }

    @Override
    public void activated(ExtensionSession session) {
        session.repeat(
            Duration.ZERO,
            Duration.ofSeconds(10),
            RepeatMode.FIXED_DELAY,
            cancellation -> {
                cancellation.throwIfCancellationRequested();
                return null;
            }
        );
    }

    @Override
    public void stop(ExtensionContext context) {
        // Managed callbacks have been retired; owned resources remain available here.
    }
}
```

The default reload policy is `RESTART_REQUIRED`. Declare `HOT_RELOAD` only when every asynchronous operation, listener, command and native callback is managed by that activation. Public non-abstract entry points require a public no-argument constructor. Add `extensions-processor` to the annotation processor path (see [Code Generation and IDE](Code-Generation-and-IDE)); it creates `META-INF/meteor/extensions.properties`. Clean build the artifact and do not compete with a handwritten index. Do not shade canonical Meteor classes inside an extension.

Use `@RequiresExtension` to declare dependency IDs, SemVer ranges and imported package trees; use `@RequiresHost` for explicit host exports, optional where applicable. Export only public contracts, not implementation packages. A provider must actually expose the imported package. An absent optional provider does not silently appear in a loader already constructed.

## Activation and administration

Hosts can use `StandaloneExtensions` or their native platform adapter, or explicitly create an `ExtensionRuntime` with `JarExtensionLoader`, a visibility `LoadEnvironment`, the shared host registry, event bus, task executor and timer scheduler. Artifact ID identifies a staged JAR; one JAR can contain multiple entry points, which share a loader and retire together. The runtime stages a copy of the input JAR, bounds descriptor size, validates metadata/dependency cycles before class loading and records an integrity fingerprint.

| Operation | Behavior |
| --- | --- |
| install / installAll | Preflight, stage and activate artifacts in dependency order |
| enable / disable | New activation or explicit reverse retirement while retaining staged bytes and data |
| reload | Fresh generation from current staged archive |
| update | Validate candidate, retire impacted generation(s), activate and restore prior known-good bytes on failure when safe |
| unload | Retire loaded code and remove staged artifact; preserve persistent data |
| forceDeactivate | Bypass restart-required policy deliberately; does not kill threads or close a live loader |
| recover | Resume safe recovery after previously blocked retirement |
| shutdown | Reverse-drain active graph, then release resources/loaders |

Check operation outcomes: `SUCCESS`, `REJECTED`, `FAILED`, `ROLLED_BACK`, `BLOCKED`, `BUSY`. Return status is not proof of retirement. A blocked generation must retain dependencies, resources and loader until managed work has exited. Shutdown the host only after safe retirement. Restart when a non-cooperating dependency cannot safely be retired.

## Managed ownership

- `start` prepares resources and may register services and listeners guarded by the generation admission gate.
- `activated` is the place to admit managed work. Use `ExtensionSession` tasks, timers, events, and `ExtensionPlatformScope` for native affinity, plus `ExtensionCommands` for command scopes.
- Adopt other owned scopes (for example a gated storage repository) with the session, and wait for their retirement before resource release.
- On disable, the gate seals, registrations are withdrawn, queued work is cancelled, and entered callbacks retire before stop/close. Do not retain an extension instance, native callback or throwable globally.
- Never load arbitrary JARs simply because they appeared in an upload directory; choose them explicitly from trusted sources.
- Parent-first canonical API types must have a single owner. Package routes are explicit per generation. Dependency metadata does not grant security isolation or a hidden global classloader search.

See [Standalone](Standalone) for an administrative example and [Performance and Security](Performance-and-Security) for concurrency and deployment guidance.
