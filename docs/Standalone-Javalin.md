# Standalone Javalin backend

## Overview

`standalone-javalin` is an optional HTTP backend platform for Java 25 applications. It composes the native Javalin 7 server with UniversalMeteor's standalone host, service registry, resource ownership, schedulers and runtime lifecycle. The ordinary standalone host and all Minecraft platforms remain independent of Javalin.

Use it for REST APIs, webhooks, WebSockets or internal HTTP services. A backend may add any storage engine, messaging transport, caching library or configuration module independently. It does not need a game SDK.

The module provides Javalin 7.3.0, a Jackson 2.23.0 JSON mapper (including Java time types) and the SLF4J API. An application can choose its own compatible SLF4J logging provider. Javalin's entire public configuration and routing API is available. The wrapper does not implement its own HTTP router or replace Javalin's native context.

## Add the dependency

Using Maven:

```xml
<dependency>
    <groupId>me.blueslime.meteor</groupId>
    <artifactId>standalone-javalin</artifactId>
    <version>4.0.0-SNAPSHOT</version>
</dependency>
```

When importing `meteor-bom`, omit the version from this dependency. With Gradle:

```kotlin
implementation("me.blueslime.meteor:standalone-javalin:4.0.0-SNAPSHOT")
```

These are the current development coordinates. Install the reactor artifacts locally first if they are not available from a configured package repository. Keep the dependency in compile scope for a standalone application: unlike a plugin SDK, the backend process owns its HTTP runtime.

```bash
./mvnw -pl :standalone-javalin -am clean install
```

## First application

Create your application's own entry point. Register routes in one configuration callback. Javalin 7 registers routes through `config.routes`.

```java
package example.backend;

import me.blueslime.meteor.core.api.MeteorIdentity;
import me.blueslime.meteor.standalone.javalin.JavalinHost;

import java.nio.file.Path;
import java.util.Map;

public final class Main {
    public static void main(String[] args) {
        JavalinHost.builder(
            MeteorIdentity.of("example:backend", "1.0.0"),
            Path.of("data")
        )
            .bind("127.0.0.1", 8080)
            .configure((meteor, config) -> {
                config.routes.get("/health", ctx -> {
                    ctx.json(Map.of("status", "ok"));
                });
            })
            .build()
            .startWithShutdownHook();
    }
}
```

After startup:

```bash
curl http://127.0.0.1:8080/health
```

Expected JSON:

```json
{"status":"ok"}
```

The data directory belongs to one running host. A different application instance should use its own path. The host loads `data/meteor.yml` (relative to the selected data directory) for its runtime settings unless the builder receives explicit `StandaloneSettings`. To adjust the host's retirement budget, change:

```yaml
runtime:
  shutdown-timeout-ms: 10000
```

The default is 5000 ms. Runtime pool settings require a fresh host activation. Use Javalin's configuration callback for HTTP-specific settings, including host, port and request limits. Closing the process or calling the host's normal shutdown releases its owned resources in order.

## Native configuration and routing

The `configure((meteor, config) -> ...)` callback receives the standalone context and real Javalin configuration. Use native Javalin API for routes, JSON mapping, plugins, exception mapping, WebSockets, request validation, middleware and server options. Consult [Javalin's official documentation](https://javalin.io/documentation) for its version-specific APIs.

Defaults are provided before the callback, so explicitly configured native options can override them. There is no global route registry. Declare routes before the server starts. Keep request- and connection-specific state out of static fields unless the service is intentionally shared and thread-safe.

```java
.configure((meteor, config) -> {
    config.router.contextPath = "/api";
    config.http.asyncTimeout = 10_000L;
    config.routes.before(ctx -> ctx.header("X-Service", "example"));

    config.routes.get("/version", ctx -> {
        ctx.json(Map.of("version", "1.0.0"));
    });

    config.routes.post("/echo", ctx -> {
        ctx.result(ctx.body());
    });

    config.routes.exception(IllegalArgumentException.class, (exception, ctx) -> {
        ctx.status(400).result("Invalid input");
    });
})
```

These example routes are public and illustrate the API. Add authentication, authorization, input size limits, validation and rate limits as appropriate for real applications. Neither the host nor a route's declaration grants an incoming client permission.

Javalin's native default maximum request size is unchanged (1,000,000 bytes). The builder defaults to loopback `127.0.0.1:8080`. Binding port `0` lets the OS choose a free port, which is useful for tests. Read `host.application().port()` after startup. To expose the service intentionally, bind another address or use a reverse proxy. Configure TLS, trusted forwarding headers, CORS (narrow origins, not unrestricted credentialed CORS), request limits and operational logging for the deployment. Avoid hard-coding tokens or database passwords.

## Compose services

Add independent `StandaloneFeature` instances with `.feature(feature)`. Feature dependencies determine startup order. The Javalin host starts HTTP after application features initialize, so route handlers can resolve already-registered services using the supplied standalone context.

A route or a service class may receive its dependencies by constructor injection or capture a typed, host-scoped service during configuration:

```java
.configure((meteor, config) -> {
    var service = meteor.services().require(MessageService.class);

    config.routes.get("/api/message", ctx -> {
        ctx.result(service.message());
    });
})
```

In this snippet, `MessageService` is an application-owned service registered by an earlier feature, not a Meteor class. Use a service implementation that is safe for concurrent requests. A service's owning feature should stop its outstanding work and release its registration at shutdown.

For storage, import only the required typed repository and engine modules, such as `storage-runtime` plus `storage-sqlite`. For polling and messaging, mount the chosen modules separately. The HTTP platform does not automatically create a database, broker, configuration schema or cache.

## Asynchronous requests

Javalin is configured to use virtual threads by default, with a 30-second native async timeout. The default virtual HTTP executor does not impose an admission limit on requests. If the native configuration disables virtual threads and does not provide its own executor, the Meteor-owned async executor uses bounded platform threads and a bounded queue from the host I/O settings. A custom native executor is caller-owned and must be managed and retired by that caller. Meteor provides separate bounded I/O and CPU executors, which remain appropriate for application-owned work and explicit admission control. Virtual threads make blocking I/O easier to manage but do not increase the capacity of a saturated storage pool.

For an operation that already returns a `CompletionStage`, use Javalin's native future support:

```java
config.routes.get("/api/async", ctx -> {
    ctx.future(() -> service.loadAsync()
        .thenAccept(ctx::json)
        .toCompletableFuture());
});
```

Here `service.loadAsync()` is an application-defined asynchronous operation returning a completion stage. Perform actual I/O or CPU work in the service and translate errors according to the API contract. Do not wrap an already-asynchronous operation in a second unconstrained executor or block on `join()` merely to obtain a response. A Javalin request timeout alone is not proof that arbitrary external work has stopped. Cancel and retire application-owned tasks through their own scopes.

When using Meteor's typed storage runtime, inspect `TaskHandle` / `TaskResult` and map the actual outcome to an HTTP response. Do not assume a rejected, cancelled or conflicted write succeeded. The example project also demonstrates adapting a Meteor worker result to Javalin:

```java
import me.blueslime.meteor.core.concurrency.TaskResult;

// In the native configuration callback:
config.routes.get("/async", ctx -> ctx.future(() -> meteor.io()
    .submit(token -> Map.of("status", "async-ok"))
    .result()
    .thenApply(TaskResult::orThrow)
    .thenAccept(ctx::json)
    .toCompletableFuture()
));
```

This is a host-owned task. Application features should use their own scopes for recurring or independently owned work.

## Running and stopping

`JavalinHost` exposes the running, borrowed native application via `application()`, the standalone context via `context()` and its service registry via `services()`.

- `start()` starts the owned host without installing a process-wide shutdown hook. An embedding application should close the host explicitly.
- `startWithShutdownHook()` starts it and installs JVM shutdown handling.
- `state()` exposes the host state.
- `close()` performs ordered retirement. HTTP stops before its dependencies are released.

Native Javalin shutdown participates in reverse feature retirement. The Jetty graceful handler stops HTTP admission and the host waits within its configured shutdown budget before dependent services retire. If a request cannot be proven retired, the host can enter `BLOCKED`; allow the outstanding work to finish and retry close. A stop failure is not a reason to forcibly release services still used by running callbacks. Close on the controlling application thread, not from an HTTP request handler or a managed worker that would be waiting for itself.

An existing standalone composition can mount `JavalinFeature` directly:

```java
var server = StandaloneHost.builder(identity, dataDirectory)
    .feature(JavalinFeature.of((meteor, config) -> {
        config.routes.get("/health", ctx -> ctx.result("ok"));
    }))
    .build();

server.start();
var app = server.services().require(Javalin.class);
```

This is a borrowed app owned by the feature. The caller should close the host, not independently stop the app. Pass explicit dependency feature IDs to `JavalinFeature.of` when routes need earlier registrations. Prefer `JavalinHost` for a new backend where HTTP must be the last feature started.

## Package a one-JAR backend

A normal Maven JAR is a library artifact with declared dependencies. Adding `standalone-javalin` gives Maven its required runtime dependencies without listing Javalin, Jetty or the JSON mapper individually. It does not know the entry point of a new application. Define the entry point in your application's project and package that application's runtime as a single executable JAR.

Use Maven Shade in the **consumer application's** POM (not in each library). This merges service resources needed by Java service discovery and writes the application's main class:

```xml
<build>
    <plugins>
        <plugin>
            <groupId>org.apache.maven.plugins</groupId>
            <artifactId>maven-shade-plugin</artifactId>
            <version>3.6.1</version>
            <executions>
                <execution>
                    <phase>package</phase>
                    <goals>
                        <goal>shade</goal>
                    </goals>
                    <configuration>
                        <shadedArtifactAttached>true</shadedArtifactAttached>
                        <shadedClassifierName>all</shadedClassifierName>
                        <createDependencyReducedPom>false</createDependencyReducedPom>
                        <filters>
                            <filter>
                                <artifact>*:*</artifact>
                                <excludes>
                                    <exclude>META-INF/*.SF</exclude>
                                    <exclude>META-INF/*.RSA</exclude>
                                    <exclude>META-INF/*.DSA</exclude>
                                    <exclude>module-info.class</exclude>
                                    <exclude>META-INF/versions/**/module-info.class</exclude>
                                </excludes>
                            </filter>
                        </filters>
                        <transformers>
                            <transformer implementation="org.apache.maven.plugins.shade.resource.ServicesResourceTransformer"/>
                            <transformer implementation="org.apache.maven.plugins.shade.resource.AppendingTransformer">
                                <resource>META-INF/LICENSE</resource>
                            </transformer>
                            <transformer implementation="org.apache.maven.plugins.shade.resource.AppendingTransformer">
                                <resource>META-INF/LICENSE.txt</resource>
                            </transformer>
                            <transformer implementation="org.apache.maven.plugins.shade.resource.AppendingTransformer">
                                <resource>META-INF/LICENSE.md</resource>
                            </transformer>
                            <transformer implementation="org.apache.maven.plugins.shade.resource.AppendingTransformer">
                                <resource>META-INF/NOTICE</resource>
                            </transformer>
                            <transformer implementation="org.apache.maven.plugins.shade.resource.AppendingTransformer">
                                <resource>META-INF/NOTICE.txt</resource>
                            </transformer>
                            <transformer implementation="org.apache.maven.plugins.shade.resource.AppendingTransformer">
                                <resource>META-INF/NOTICE.md</resource>
                            </transformer>
                            <transformer implementation="org.apache.maven.plugins.shade.resource.ManifestResourceTransformer">
                                <mainClass>example.backend.Main</mainClass>
                                <manifestEntries>
                                    <Multi-Release>true</Multi-Release>
                                </manifestEntries>
                            </transformer>
                        </transformers>
                    </configuration>
                </execution>
            </executions>
        </plugin>
    </plugins>
</build>
```

Choose one logging provider in the application if logging to an SLF4J implementation is desired. Do not combine incompatible providers or relocate Jetty/Javalin packages indiscriminately: native service loading and reflection depend on their expected metadata. Carry Meteor's license and attribution, and the required notices for every dependency. Check the final distribution before publishing it.

```bash
mvn clean package
java -jar target/example-backend-1.0.0-all.jar
```

Replace the filename with the actual artifact ID and version of your application. The ordinary JAR without the `all` classifier remains a thin artifact.

The repository includes a complete independent Maven consumer in `examples/standalone-javalin`. It has only the platform dependency and an optional SLF4J-to-JUL logging provider.

```bash
./mvnw -pl :standalone-javalin -am clean install
./mvnw -f examples/standalone-javalin/pom.xml clean package
java -jar examples/standalone-javalin/target/meteor-javalin-example.jar 8080 data
```

Test both `GET /health` and `GET /async` on loopback. This sample's POM replaces the thin artifact instead of attaching an `all` classifier, so use the exact filename shown above. It preserves service discovery, multi-release metadata and shared dependency notices. When building your own distribution, inspect its actual dependency license requirements.

## Migrating a v3 backend

A typical v3 application combined a platform service bootstrap with a separate Javalin service and manually declared HTTP, JSON and lifecycle libraries. With v4:

1. Replace the old runtime/bootstrap dependency with `standalone-javalin`.
2. Put application services into host-owned standalone features, including database shutdown and callback retirement.
3. Move Javalin creation/configuration and route registration into the `configure` callback.
4. Preserve route handlers, status codes, validation, authentication policies and API payloads. They are still application responsibilities.
5. Replace the old generic storage dependency with only the specific v4 storage modules and migrate persisted data explicitly.
6. Keep the application's own dependencies for genuinely independent functions, such as a cache, mail provider or OAuth library. Remove a direct dependency only if it is no longer needed and the new Maven dependency graph supplies what the code uses.
7. Run route-contract, startup-rollback and shutdown tests against a loopback test server before switching a deployed backend.

This platform does not migrate an existing application automatically or change the backend contract. It supplies the common infrastructure so each project can concentrate on its domain and routes.

[Home](Home) · [Javalin documentation](https://javalin.io/documentation)
