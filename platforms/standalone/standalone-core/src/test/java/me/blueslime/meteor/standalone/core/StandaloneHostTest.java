package me.blueslime.meteor.standalone.core;

import me.blueslime.meteor.core.api.*;
import me.blueslime.meteor.core.concurrency.TaskLimits;
import me.blueslime.meteor.core.time.TimerLimits;
import me.blueslime.meteor.core.events.Event;
import me.blueslime.meteor.configuration.api.*;
import me.blueslime.meteor.configuration.runtime.ConfigurationChanged;
import me.blueslime.meteor.serialization.api.Codecs;
import me.blueslime.meteor.platforms.api.*;
import me.blueslime.meteor.platforms.scheduler.SchedulerLimits;
import me.blueslime.meteor.standalone.events.StandaloneLifecycleEvent;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

class StandaloneHostTest {
    @TempDir
    Path temp;
    static final MeteorIdentity ID = MeteorIdentity.of("app:test", "2.3.4");
    static final NamespacedKey A = NamespacedKey.parse("test:a"), B = NamespacedKey.parse("test:b");

    static StandaloneSettings fast() {
        var timeout = Duration.ofMillis(100);
        return new StandaloneSettings(
            new TaskLimits(2, 8, timeout),
            new TaskLimits(1, 4, timeout),
            new SchedulerLimits(8, 4, timeout),
            new TimerLimits(8, timeout),
            timeout
        );
    }

    @Test
    void yamlBootstrapFeatureOrderAndTerminalHostEvent() throws Exception {
        var calls = new ArrayList<String>();
        var states = new ArrayList<PlatformState>();
        var first = StandaloneFeature.of(
            A,
            ctx -> new StandaloneFeature.Session() {
                public void start() {
                    calls.add("a+");
                    ctx.services().register(String.class, "a");
                }

                public void quiesce() {
                    assertEquals("a", ctx.services().require(String.class));
                    calls.add("aq");
                }

                public void close() {
                    calls.add("a-");
                }
            }
        );
        var second = StandaloneFeature.of(
            B,
            ctx -> new StandaloneFeature.Session() {
                public void start() {
                    assertEquals("a", ctx.services().require(String.class));
                    calls.add("b+");
                }

                public void quiesce() {
                    calls.add("bq");
                }

                public void close() {
                    calls.add("b-");
                }
            },
            A
        );
        var host = StandaloneHost.builder(ID, temp.resolve("host"))
            .feature(second)
            .feature(first)
            .build();
        host.events()
            .subscribe(StandaloneLifecycleEvent.class, A, event -> states.add(event.current()));
        try (host) {
            host.start();
            assertEquals(PlatformState.RUNNING, host.state());
            assertEquals(List.of(A, B), host.featureOrder());
            assertEquals("a", host.services().require(String.class));
            assertEquals("4.0.0", host.context().meteorVersion().toString());
            assertTrue(Files.isRegularFile(host.context().paths().root().resolve("meteor.yml")));
        }
        assertEquals(List.of("a+", "b+", "bq", "aq", "b-", "a-"), calls);
        assertEquals(
            List.of(
                PlatformState.STARTING,
                PlatformState.RUNNING,
                PlatformState.STOPPING,
                PlatformState.STOPPED
            ),
            states
        );
        assertTrue(host.events().integrationBus().isClosed());
        assertThrows(IllegalStateException.class, host::start);
    }

    @Test
    void invalidConfigRollsBackAndReleasesLease() throws Exception {
        Path root = Files.createDirectory(temp.resolve("invalid"));
        Files.writeString(
            root.resolve("meteor.yml"),
            "runtime: {io: {parallelism: 4, max-outstanding: 2}}"
        );
        var host = StandaloneHost.builder(ID, root).build();
        assertThrows(StandaloneStartupException.class, host::start);
        assertEquals(PlatformState.FAILED, host.state());
        try (var replacement = StandaloneHost.builder(ID, root).settings(fast()).build()) {
            replacement.start();
            assertEquals(PlatformState.RUNNING, replacement.state());
        }
    }

    @Test
    void rootLeaseAndServiceIsolationAcrossHosts() throws Exception {
        try (var one = StandaloneHost.builder(ID, temp.resolve("one")).settings(fast()).build();
            var two = StandaloneHost.builder(ID, temp.resolve("two")).settings(fast()).build()) {
            one.start();
            two.start();
            one.services().register(String.class, "one");
            assertTrue(two.services().find(String.class).isEmpty());
            var collision = StandaloneHost.builder(ID, temp.resolve("one")).settings(fast()).build();
            assertThrows(StandaloneStartupException.class, collision::start);
            assertEquals(PlatformState.FAILED, collision.state());
            assertEquals("one", one.services().require(String.class));
            assertNotSame(one.scheduler(), two.scheduler());
        }
    }

    @Test
    void appConfigurationGeneratedReloadedAndEvented() throws Exception {
        try (var host = StandaloneHost.builder(ID, temp.resolve("config")).settings(fast()).build()) {
            host.start();
            var context = host.context();
            var key = ConfigKey.defaulted("value", Codecs.INT, 10).check(v -> v > 0, "positive");
            var def = new ConfigurationDefinition<>(ConfigurationSchema.of(key), v -> v.get(key));
            var revisions = new ArrayList<Long>();
            host.events()
                .subscribe(
                    ConfigurationChanged.class,
                    A,
                    event -> revisions.add(event.revision())
                );
            var handle = context.openConfiguration(A, Path.of("config/app.yml"), def);
            assertTrue(handle.initialize().successful());
            assertEquals(10, handle.snapshot().value());
            Files.writeString(context.paths().resolve("config/app.yml"), "value: 25");
            assertTrue(handle.reload().successful());
            assertEquals(25, handle.snapshot().value());
            assertEquals(List.of(1L, 2L), revisions);
            assertThrows(
                IllegalArgumentException.class,
                () -> context.openConfiguration(B, Path.of("meteor.yml"), def)
            );
            assertThrows(
                IllegalArgumentException.class,
                () -> context.openConfiguration(B, Path.of("config/app.yml"), def)
            );
            assertThrows(
                java.io.IOException.class,
                () -> context.paths().resolve("../outside.yml")
            );
        }
    }

    @Test
    void dependencyValidationAndStartupRollback() {
        var first = StandaloneFeature.of(A, ctx -> new StandaloneFeature.Session() {});
        assertThrows(
            IllegalArgumentException.class,
            () -> StandaloneHost.builder(ID, temp.resolve("unused"))
                .feature(first)
                .feature(first)
                .build()
        );
        assertThrows(
            IllegalArgumentException.class,
            () -> StandaloneHost.builder(ID, temp.resolve("unused"))
                .feature(
                    StandaloneFeature.of(
                        A,
                        ctx -> new StandaloneFeature.Session() {},
                        B
                    )
                )
                .build()
        );
        assertThrows(
            IllegalArgumentException.class,
            () -> StandaloneHost.builder(ID, temp.resolve("unused"))
                .feature(
                    StandaloneFeature.of(
                        A,
                        ctx -> new StandaloneFeature.Session() {},
                        B
                    )
                )
                .feature(
                    StandaloneFeature.of(
                        B,
                        ctx -> new StandaloneFeature.Session() {},
                        A
                    )
                )
                .build()
        );
        var calls = new ArrayList<String>();
        var feature = StandaloneFeature.of(
            A,
            ctx -> new StandaloneFeature.Session() {
                public void start() {
                    calls.add("start");
                    throw new IllegalStateException("fail");
                }

                public void quiesce() {
                    calls.add("quiesce");
                }

                public void close() {
                    calls.add("close");
                }
            }
        );
        var host = StandaloneHost.builder(ID, temp.resolve("rollback"))
            .settings(fast())
            .feature(feature)
            .build();
        assertThrows(StandaloneStartupException.class, host::start);
        assertEquals(List.of("start", "quiesce", "close"), calls);
        assertEquals(PlatformState.FAILED, host.state());
    }

    @Test
    void blockedFeatureKeepsDependenciesAndDataLeaseUntilRetry() throws Exception {
        var ready = new java.util.concurrent.atomic.AtomicBoolean();
        var calls = new ArrayList<String>();
        var dependency = StandaloneFeature.of(
            A,
            ctx -> new StandaloneFeature.Session() {
                public void start() {
                    ctx.services().register(String.class, "dependency");
                }

                public void quiesce() {
                    calls.add("a-quiesced");
                }

                public void close() {
                    calls.add("a-closed");
                }
            }
        );
        var borrower = StandaloneFeature.of(
            B,
            ctx -> new StandaloneFeature.Session() {
                public void quiesce() {
                    if (!ready.get()) {
                        throw new IllegalStateException("live callback");
                    }
                    calls.add("b-quiesced");
                }

                public void close() {
                    assertEquals(
                        "dependency",
                        ctx.services().require(String.class)
                    );
                    calls.add("b-closed");
                }
            },
            A
        );
        var root = temp.resolve("blocked");
        var host = StandaloneHost.builder(ID, root)
            .settings(fast())
            .feature(dependency)
            .feature(borrower)
            .build();
        host.start();
        var context = host.context();
        try {
            assertThrows(StandaloneShutdownException.class, host::close);
            assertEquals(PlatformState.BLOCKED, host.state());
            assertTrue(calls.isEmpty());
            assertEquals("dependency", context.services().require(String.class));
            var contender = StandaloneHost.builder(ID, root).settings(fast()).build();
            assertThrows(StandaloneStartupException.class, contender::start);
        } finally {
            ready.set(true);
            host.close();
        }
        assertEquals(List.of("b-quiesced", "a-quiesced", "b-closed", "a-closed"), calls);
        assertEquals(PlatformState.STOPPED, host.state());
    }

    @Test
    void directWorkerIgnoringInterruptionKeepsServicesUntilRetry() throws Exception {
        var host = StandaloneHost.builder(ID, temp.resolve("worker")).settings(fast()).build();
        host.start();
        var context = host.context();
        context.services().register(String.class, "alive");
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var task = context.io()
            .submit(
                c -> {
                    entered.countDown();
                    while (true) {
                        try {
                            release.await();
                            break;
                        } catch (InterruptedException ignored) {}
                    }
                    return null;
                }
            );
        try {
            assertTrue(entered.await(3, TimeUnit.SECONDS));
            assertThrows(StandaloneShutdownException.class, host::close);
            assertEquals(PlatformState.BLOCKED, host.state());
            assertEquals("alive", context.services().require(String.class));
        } finally {
            release.countDown();
            task.await(Duration.ofSeconds(3));
            host.close();
        }
        assertEquals(PlatformState.STOPPED, host.state());
    }

    record Ping() implements Event {}

    @Test
    void hostEventCallbackMustRetireBeforeFeaturesClose() throws Exception {
        var host = StandaloneHost.builder(ID, temp.resolve("event")).settings(fast()).build();
        host.start();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        host.events()
            .subscribe(
                Ping.class,
                A,
                event -> {
                    entered.countDown();
                    release.await();
                }
            );
        var thread = Thread.ofPlatform().start(() -> host.events().publish(new Ping()));
        try {
            assertTrue(entered.await(3, TimeUnit.SECONDS));
            assertThrows(StandaloneShutdownException.class, host::close);
            assertEquals(PlatformState.BLOCKED, host.state());
        } finally {
            release.countDown();
            thread.join(3000);
            host.close();
        }
        assertEquals(PlatformState.STOPPED, host.state());
    }
}
