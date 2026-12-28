package me.blueslime.meteor.standalone.javalin;

import io.javalin.Javalin;
import io.javalin.http.util.AsyncExecutor;
import io.javalin.util.Util;
import me.blueslime.meteor.core.api.MeteorIdentity;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.platforms.api.PlatformState;
import me.blueslime.meteor.standalone.core.StandaloneFeature;
import me.blueslime.meteor.standalone.core.StandaloneHost;
import me.blueslime.meteor.standalone.core.StandaloneSettings;
import me.blueslime.meteor.standalone.core.StandaloneShutdownException;
import me.blueslime.meteor.standalone.core.StandaloneStartupException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

final class JavalinHostTest {
    private static final MeteorIdentity IDENTITY = MeteorIdentity.of("test:backend", "1.0.0");
    private static final NamespacedKey SERVICES = NamespacedKey.parse("test:services");

    @TempDir
    Path root;

    @Test
    void nativeRoutesJsonVirtualThreadsAndFeatureOrder() throws Exception {
        var released = new AtomicBoolean();
        try (var host = JavalinHost.builder(IDENTITY, root)
            .bind("127.0.0.1", 0)
            .feature(service(released))
            .configure((meteor, config) -> {
                assertFalse(released.get());
                assertEquals("hello", meteor.services().require(String.class));
                config.router.contextPath = "/api";
                config.routes.before(ctx -> ctx.header("X-Test", "native"));
                config.routes.get("/health", ctx -> ctx.json(
                    Map.of(
                        "greeting", meteor.services().require(String.class),
                        "virtual", Thread.currentThread().isVirtual(),
                        "time", Instant.EPOCH
                    )
                ));
                config.routes.post("/echo", ctx -> ctx.json(ctx.bodyAsClass(Message.class)));
                config.routes.get("/async", ctx -> ctx.async(
                    () -> ctx.result("virtual=" + Thread.currentThread().isVirtual())
                ));
                config.routes.exception(IllegalArgumentException.class, (exception, ctx) ->
                    ctx.status(400).result(exception.getMessage())
                );
                config.routes.get("/error", ctx -> {
                    throw new IllegalArgumentException("bad");
                });
            })
            .build()
            .start()) {
            assertSame(host.application(), host.services().require(Javalin.class));
            assertEquals(PlatformState.RUNNING, host.state());

            var port = host.application().port();
            try (var client = HttpClient.newHttpClient()) {
                var health = client.send(get(port, "/api/health"), HttpResponse.BodyHandlers.ofString());
                assertEquals(200, health.statusCode());
                assertEquals("native", health.headers().firstValue("X-Test").orElseThrow());
                assertTrue(health.body().contains("\"greeting\":\"hello\""), health.body());
                assertTrue(health.body().contains("\"virtual\":true"), health.body());
                assertTrue(health.body().contains("\"time\""), health.body());

                var echo = client.send(
                    HttpRequest.newBuilder(uri(port, "/api/echo"))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString("{\"value\":\"example\"}"))
                        .build(),
                    HttpResponse.BodyHandlers.ofString()
                );
                assertEquals("{\"value\":\"example\"}", echo.body());
                assertEquals(
                    "virtual=true",
                    client.send(get(port, "/api/async"), HttpResponse.BodyHandlers.ofString()).body()
                );
                var error = client.send(get(port, "/api/error"), HttpResponse.BodyHandlers.ofString());
                assertEquals(400, error.statusCode());
                assertEquals("bad", error.body());
            }
        }
        assertTrue(released.get());
    }

    @Test
    void drainsAnInFlightFutureBeforeReleasingItsService() throws Exception {
        var released = new AtomicBoolean();
        var arrived = new CountDownLatch(1);
        var completion = new CompletableFuture<String>();
        var host = JavalinHost.builder(IDENTITY, root)
            .bind("127.0.0.1", 0)
            .feature(service(released))
            .configure((meteor, config) -> config.routes.get("/pending", ctx -> {
                ctx.future(() -> completion.thenAccept(value -> {
                    assertFalse(released.get());
                    ctx.result(value + meteor.services().require(String.class));
                }));
                arrived.countDown();
            }))
            .build()
            .start();

        try (var client = HttpClient.newHttpClient()) {
            var response = client.sendAsync(
                get(host.application().port(), "/pending"),
                HttpResponse.BodyHandlers.ofString()
            );
            assertTrue(arrived.await(5, TimeUnit.SECONDS));
            var shutdown = CompletableFuture.runAsync(host::close);

            try {
                assertFalse(shutdown.isDone());
                assertFalse(released.get());
                completion.complete("async-");
                assertEquals("async-hello", response.get(5, TimeUnit.SECONDS).body());
                shutdown.get(5, TimeUnit.SECONDS);
                assertTrue(released.get());
                assertEquals(PlatformState.STOPPED, host.state());
            } finally {
                completion.complete("async-");
                shutdown.get(5, TimeUnit.SECONDS);
            }
        } finally {
            host.close();
        }
    }

    @Test
    void blocksShutdownWhenRetirementCannotBeProvenAndAllowsRetry() throws Exception {
        var released = new AtomicBoolean();
        var arrived = new CountDownLatch(1);
        var future = new CompletableFuture<String>();
        var defaults = StandaloneSettings.defaults();
        var settings = new StandaloneSettings(
            defaults.io(),
            defaults.cpu(),
            defaults.scheduler(),
            defaults.timers(),
            Duration.ofMillis(100)
        );
        var host = JavalinHost.builder(IDENTITY, root)
            .bind("127.0.0.1", 0)
            .settings(settings)
            .feature(service(released))
            .configure((meteor, config) -> config.routes.get("/hold", ctx -> {
                ctx.future(() -> future.thenAccept(ctx::result));
                arrived.countDown();
            }))
            .build()
            .start();

        try (var client = HttpClient.newHttpClient()) {
            var response = client.sendAsync(
                get(host.application().port(), "/hold"),
                HttpResponse.BodyHandlers.ofString()
            );
            assertTrue(arrived.await(5, TimeUnit.SECONDS));
            assertThrows(StandaloneShutdownException.class, host::close);
            assertEquals(PlatformState.BLOCKED, host.state());
            assertFalse(released.get());

            future.complete("done");
            assertEquals("done", response.get(5, TimeUnit.SECONDS).body());
        } finally {
            future.complete("done");
            host.close();
        }
        assertEquals(PlatformState.STOPPED, host.state());
        assertTrue(released.get());
    }

    @Test
    void startupFailureReleasesApplicationFeaturesAndRootLease() throws Exception {
        var released = new AtomicBoolean();

        try (var occupied = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            var host = JavalinHost.builder(IDENTITY, root)
                .bind("127.0.0.1", occupied.getLocalPort())
                .feature(service(released))
                .build();

            assertThrows(StandaloneStartupException.class, host::start);
            assertEquals(PlatformState.FAILED, host.state());
            assertTrue(released.get());
            host.close();
        }

        try (var next = JavalinHost.builder(IDENTITY, root)
            .bind("127.0.0.1", 0)
            .build()
            .start()) {
            assertTrue(next.application().port() > 0);
        }
    }

    @Test
    void explicitFeatureMountAndNativeConfigurationAreReusable() throws Exception {
        var released = new AtomicBoolean();
        var bound = new AtomicReference<Javalin>();
        var feature = JavalinFeature.of((meteor, config) -> {
            config.jetty.host = "127.0.0.1";
            config.jetty.port = 0;
            config.concurrency.useVirtualThreads = false;
            config.routes.get("/test", ctx -> ctx.async(() -> {
                bound.set(meteor.services().require(Javalin.class));
                ctx.result("virtual=" + Thread.currentThread().isVirtual());
            }));
        }, SERVICES);

        try (var host = StandaloneHost.builder(IDENTITY, root)
            .feature(feature)
            .feature(service(released))
            .build()
            .start();
            var client = HttpClient.newHttpClient()) {
            var javalin = host.services().require(Javalin.class);
            assertEquals(
                "virtual=false",
                client.send(get(javalin.port(), "/test"), HttpResponse.BodyHandlers.ofString()).body()
            );
            assertSame(javalin, bound.get());
        }

        assertTrue(released.get());
        var builder = JavalinHost.builder(IDENTITY, root.resolve("other"))
            .bind("127.0.0.1", 0);
        try (var first = builder.build().startWithShutdownHook()) {
            assertSame(first, first.startWithShutdownHook());
            assertTrue(first.application().port() > 0);
        }
        try (var second = builder.build().start()) {
            assertTrue(second.application().port() > 0);
        }
    }

    @Test
    void blockingHandlerPreventsPrematureServiceRelease() throws Exception {
        var released = new AtomicBoolean();
        var arrived = new CountDownLatch(1);
        var finish = new CountDownLatch(1);
        var defaults = StandaloneSettings.defaults();
        var settings = new StandaloneSettings(
            defaults.io(),
            defaults.cpu(),
            defaults.scheduler(),
            defaults.timers(),
            Duration.ofMillis(100)
        );
        var host = JavalinHost.builder(IDENTITY, root)
            .bind("127.0.0.1", 0)
            .settings(settings)
            .feature(service(released))
            .configure((meteor, config) -> config.routes.get("/blocking", ctx -> {
                arrived.countDown();
                assertTrue(finish.await(5, TimeUnit.SECONDS));
                assertFalse(released.get());
                ctx.result(meteor.services().require(String.class));
            }))
            .build()
            .start();

        try (var client = HttpClient.newHttpClient()) {
            var response = client.sendAsync(
                get(host.application().port(), "/blocking"),
                HttpResponse.BodyHandlers.ofString()
            );
            assertTrue(arrived.await(5, TimeUnit.SECONDS));
            assertThrows(StandaloneShutdownException.class, host::close);
            assertEquals(PlatformState.BLOCKED, host.state());
            assertFalse(released.get());
            finish.countDown();
            assertEquals("hello", response.get(5, TimeUnit.SECONDS).body());
        } finally {
            finish.countDown();
            host.close();
        }
        assertTrue(released.get());
    }

    @Test
    void customNativeExecutorRemainsApplicationOwned() throws Exception {
        try (var executor = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().name("custom-http-async").factory()
        )) {
            try (var host = JavalinHost.builder(IDENTITY, root)
                .bind("127.0.0.1", 0)
                .configure((meteor, config) -> {
                    config.concurrency.executor = Util.createLazy(() -> new AsyncExecutor(executor));
                    config.routes.get("/custom", ctx -> ctx.async(
                        () -> ctx.result(Thread.currentThread().getName())
                    ));
                })
                .build()
                .start();
                 var client = HttpClient.newHttpClient()) {
                assertEquals(
                    "custom-http-async",
                    client.send(
                        get(host.application().port(), "/custom"),
                        HttpResponse.BodyHandlers.ofString()
                    ).body()
                );
            }

            assertFalse(executor.isShutdown());
            assertEquals(42, executor.submit(() -> 42).get(5, TimeUnit.SECONDS));
        }
    }

    private static StandaloneFeature service(AtomicBoolean released) {
        return StandaloneFeature.of(SERVICES, context -> new StandaloneFeature.Session() {
            @Override
            public void start() {
                context.services().register(String.class, "hello");
            }

            @Override
            public void close() {
                released.set(true);
            }
        });
    }

    private static URI uri(int port, String path) {
        return URI.create("http://127.0.0.1:" + port + path);
    }

    private static HttpRequest get(int port, String path) {
        return HttpRequest.newBuilder(uri(port, path))
            .timeout(Duration.ofSeconds(10))
            .GET()
            .build();
    }

    public record Message(String value) {}
}
