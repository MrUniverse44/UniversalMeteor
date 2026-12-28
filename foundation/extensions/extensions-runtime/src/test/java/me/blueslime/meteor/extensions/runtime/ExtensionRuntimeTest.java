package me.blueslime.meteor.extensions.runtime;

import me.blueslime.meteor.container.runtime.ServiceContainer;
import me.blueslime.meteor.core.api.*;
import me.blueslime.meteor.core.concurrency.*;
import me.blueslime.meteor.core.events.EventBus;
import me.blueslime.meteor.core.lifecycle.LifecycleTimeouts;
import me.blueslime.meteor.core.time.*;
import me.blueslime.meteor.extensions.api.*;
import me.blueslime.meteor.extensions.loader.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;
import static me.blueslime.meteor.extensions.runtime.OperationReport.Outcome.*;
import static me.blueslime.meteor.extensions.runtime.RuntimeJars.*;

class ExtensionRuntimeTest {
    @TempDir
    Path root;
    private ServiceContainer host;
    private TaskExecutor work;
    private TimerScheduler timers;
    private EventBus events;
    private RuntimeProbe probe;
    private ExtensionRuntime runtime;
    private static final NamespacedKey A = NamespacedKey.parse("art:a"),
        B = NamespacedKey.parse("art:b"),
        C = NamespacedKey.parse("art:c");

    @BeforeEach
    void setup() throws Exception {
        host = new ServiceContainer();
        probe = new RuntimeProbe();
        host.register(RuntimeProbe.class, probe);
        work = TaskExecutor.io("extension-test", TaskLimits.of(8, 64));
        timers = new TimerScheduler("extension-test", work, TimerLimits.of(64));
        events = new EventBus();
        runtime = new ExtensionRuntime(
            new JarExtensionLoader(root.resolve("stage"), LoaderLimits.defaults()),
            LoadEnvironment.standalone(MeteorVersion.parse("4.0.0")),
            root.resolve("data"),
            work,
            timers,
            events,
            host,
            new RuntimeOptions(Duration.ofMillis(250), LifecycleTimeouts.DEFAULT)
        );
    }

    @AfterEach
    void teardown() {
        probe.release.countDown();
        try {
            runtime.shutdown();
        } finally {
            timers.close();
            work.close();
            events.close();
            host.close();
        }
    }

    private ArtifactSnapshot snap(NamespacedKey id) {
        return runtime.snapshots().get(id);
    }

    private void result(OperationReport report, OperationReport.Outcome expected) {
        assertEquals(expected, report.outcome(), report.toString());
    }

    private void until(BooleanSupplier condition) throws Exception {
        long end = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (!condition.getAsBoolean() && System.nanoTime() < end) {
            Thread.sleep(5);
        }
        assertTrue(condition.getAsBoolean(), "condition never reached");
    }

    private Path provider(String file, String version, String marker, String extra)
        throws Exception {
        return single(
            root,
            file,
            spec("demo:a", version, "fixture.Main"),
            """
                c.provide(RuntimeProbe.Value.class, () -> "%s");
                p.add("start-%s");
                p.directory.set(c.dataDirectory());
                c.own("resource", () -> { check(); p.add("close-%s"); });
                c.session().subscribe(RuntimeProbe.Ping.class, e -> { check(); p.add("event-%s"); });
                %s
                """
                .formatted(marker, marker, marker, marker, extra),
            "",
            "p.add(\"stop-" + marker + "\");"
        );
    }

    private Path consumer(String file, String range) throws Exception {
        return single(
            root,
            file,
            spec("demo:b", "1.0.0", "fixture.Consumer", dep("demo:a", range, false)),
            """
                var value = c.find(RuntimeProbe.Value.class).orElseThrow();
                p.add("consumer-start-" + value.value());
                c.own("check-provider", () -> p.add("consumer-close-" + value.value()));
                """,
            "",
            "p.add(\"consumer-stop-\" + c.find(RuntimeProbe.Value.class).orElseThrow().value());"
        );
    }

    @Test
    void installSameFilenameUpdateReloadDisableEnableUnloadWithOwnership() throws Exception {
        var jar = provider("incoming.jar", "1.0.0", "one", "");
        result(runtime.install(A, jar), SUCCESS);
        var first = snap(A);
        Path dir = probe.directory.get();
        Files.writeString(dir.resolve("persist.txt"), "saved");
        events.publish(new RuntimeProbe.Ping());
        assertEquals(List.of("start-one", "event-one"), probe.calls);
        provider("incoming.jar", "2.0.0", "two", "");
        result(runtime.update(A, jar), SUCCESS);
        var second = snap(A);
        assertNotEquals(first.generation(), second.generation());
        assertNotEquals(first.sha256(), second.sha256());
        assertNotEquals(
            first.activations().getFirst().activation(),
            second.activations().getFirst().activation()
        );
        assertEquals(dir, probe.directory.get());
        assertEquals("saved", Files.readString(dir.resolve("persist.txt")));
        events.publish(new RuntimeProbe.Ping());
        assertEquals(
            List.of(
                "start-one",
                "event-one",
                "stop-one",
                "close-one",
                "start-two",
                "event-two"
            ),
            probe.calls
        );
        result(runtime.reload(A), SUCCESS);
        assertNotEquals(second.generation(), snap(A).generation());
        result(runtime.disable(A, false), SUCCESS);
        assertEquals(ExtensionState.INACTIVE, snap(A).state());
        assertNull(snap(A).generation());
        assertEquals(0, events.subscriptionCount());
        result(runtime.enable(A), SUCCESS);
        result(runtime.unload(A, false), SUCCESS);
        assertNull(snap(A));
        assertEquals(0, events.subscriptionCount());
        assertEquals("saved", Files.readString(dir.resolve("persist.txt")));
        try (var paths = Files.walk(root.resolve("stage"))) {
            assertEquals(0, paths.filter(Files::isRegularFile).count());
        }
    }

    @Test
    void updateRestartsConsumersOnlyAndRejectsNonCascade() throws Exception {
        result(runtime.install(A, provider("a.jar", "1.0.0", "one", "")), SUCCESS);
        result(runtime.install(B, consumer("b.jar", "*")), SUCCESS);
        result(
            runtime.install(
                C,
                single(
                    root,
                    "c.jar",
                    spec("demo:c", "1.0.0", "fixture.Other"),
                    "p.add(\"other\");",
                    "",
                    ""
                )
            ),
            SUCCESS
        );
        var a = snap(A).generation();
        var b = snap(B).generation();
        var c = snap(C).generation();
        result(runtime.disable(A, false), REJECTED);
        result(runtime.update(A, provider("a2.jar", "2.0.0", "two", "")), SUCCESS);
        assertNotEquals(a, snap(A).generation());
        assertNotEquals(b, snap(B).generation());
        assertEquals(c, snap(C).generation());
        assertTrue(probe.calls.indexOf("consumer-close-one") < probe.calls.indexOf("stop-one"));
        assertTrue(probe.calls.indexOf("start-two") < probe.calls.indexOf("consumer-start-two"));
        assertEquals(Set.of(A), snap(B).boundArtifacts());
        result(runtime.disable(A, true), SUCCESS);
        assertEquals(ExtensionState.INACTIVE, snap(B).state());
        assertEquals(ExtensionState.ACTIVE, snap(C).state());
        result(runtime.enable(B), REJECTED);
        result(runtime.enable(A), SUCCESS);
        result(runtime.enable(B), SUCCESS);
    }

    @Test
    void namedScopedConstructionResolvesDeclaredDependencyAcrossReload() throws Exception {
        var provider = spec("demo:a", "1.0.0", "fixture.Main");
        var named = "c.provide(me.blueslime.meteor.container.api.ServiceKey.of(RuntimeProbe.Value.class, \"named\"), () -> \"%s\");";
        result(
            runtime.install(
                A,
                single(root, "named-a.jar", provider, named.formatted("one"), "", "")
            ),
            SUCCESS
        );
        var consumer = spec("demo:b", "1.0.0", "fixture.Consumer", dep("demo:a", "*", false));
        var b = jar(
            root,
            "named-b.jar",
            List.of(consumer),
            Map.of(
                consumer.entrypoint(),
                source(
                    consumer.entrypoint(),
                    """
                        var helper = c.create(Helper.class);
                        if (!helper.output().equals(c.require(String.class,"local"))) throw new AssertionError();
                        p.add("scoped-" + helper.output());
                        """,
                    "p.add(s.require(String.class,\"local\"));",
                    ""
                ),
                "fixture.Helper",
                """
                    package fixture;
                    import me.blueslime.meteor.implementation.data.*;
                    import me.blueslime.meteor.extensions.runtime.RuntimeProbe;
                    public final class Helper {
                        private final RuntimeProbe.Value value;
                        @Implement public Helper(@Implement(identifier="named") RuntimeProbe.Value value) { this.value=value; }
                        @Register(identifier="local") public String output() { return value.value(); }
                    }
                    """
            )
        );
        result(runtime.install(B, b), SUCCESS);
        assertEquals(List.of("scoped-one", "one"), probe.calls);
        assertTrue(host.find(String.class, "local").isEmpty());
        assertTrue(host.find(RuntimeProbe.Value.class, "named").isEmpty());
        var replacement = spec("demo:a", "2.0.0", "fixture.Main");
        result(
            runtime.update(
                A,
                single(root, "named-a2.jar", replacement, named.formatted("two"), "", "")
            ),
            SUCCESS
        );
        assertEquals(List.of("scoped-one", "one", "scoped-two", "two"), probe.calls);
        assertTrue(host.find(String.class, "local").isEmpty());
    }

    @Test
    void scopedCreateRejectsCollisionWithoutPartialPublication() throws Exception {
        var spec = spec("demo:a", "1.0.0", "fixture.Main");
        var jar = jar(
            root,
            "collision.jar",
            List.of(spec),
            Map.of(
                spec.entrypoint(),
                source(
                    spec.entrypoint(),
                    """
                        c.provide(me.blueslime.meteor.container.api.ServiceKey.of(String.class,"taken"),"original");
                        try { c.create(Helper.class); throw new AssertionError("expected collision"); }
                        catch (IllegalStateException expected) {}
                        if (c.find(String.class,"other").isPresent()) throw new AssertionError("partial export");
                        if (!c.require(String.class,"taken").equals("original")) throw new AssertionError("replaced");
                        p.add("atomic");
                        """,
                    "",
                    ""
                ),
                "fixture.Helper",
                """
                    package fixture;
                    import me.blueslime.meteor.implementation.data.*;
                    public final class Helper {
                        @Register(identifier="other") public String other() { return "other"; }
                        @Register(identifier="taken") public String taken() { return "replacement"; }
                    }
                    """
            )
        );
        result(runtime.install(A, jar), SUCCESS);
        assertEquals(List.of("atomic"), probe.calls);
        assertTrue(host.find(String.class, "taken").isEmpty());
    }

    @Test
    void batchBootstrapResolvesUnorderedRequiredDependenciesAndRejectsArtifactCycles()
        throws Exception {
        var a = provider("a.jar", "1.0.0", "one", "");
        var b = consumer("b.jar", "*");
        result(runtime.installAll(Map.of(B, b, A, a)), SUCCESS);
        assertTrue(probe.calls.indexOf("start-one") < probe.calls.indexOf("consumer-start-one"));
        result(runtime.shutdown(), SUCCESS);
    }

    @Test
    void failedParallelStageDoesNotActivateOrLeakSuccessfulArchives() throws Exception {
        var good = provider("parallel-good.jar", "1.0.0", "one", "");
        var bad = Files.writeString(root.resolve("parallel-bad.jar"), "not a jar");
        // A failed archive may complete before or after a valid sibling. Both must be collected.
        assertFalse(runtime.installAll(Map.of(A, bad, B, good)).successful());
        assertTrue(runtime.snapshots().isEmpty());
        assertTrue(probe.calls.isEmpty());
        try (var files = Files.walk(root.resolve("stage"))) {
            assertEquals(0, files.filter(Files::isRegularFile).count());
        }
        result(runtime.install(A, good), SUCCESS);
    }

    @Test
    void batchRejectsArtifactLevelCycleBeforeAnyHook() throws Exception {
        // Entry-level graph A1 -> B1 -> A2 has no cycle, but the two shared JAR loaders would.
        var a1 = spec("demo:a1", "1.0.0", "one.Main", dep("demo:b1", "*", false));
        var a2 = spec("demo:a2", "1.0.0", "one.Other");
        var b1 = spec("demo:b1", "1.0.0", "two.Main", dep("demo:a2", "*", false));
        var a = jar(
            root,
            "a.jar",
            List.of(a1, a2),
            Map.of(
                a1.entrypoint(),
                source(a1.entrypoint(), "p.add(\"start\");", "", ""),
                a2.entrypoint(),
                source(a2.entrypoint(), "p.add(\"start\");", "", "")
            )
        );
        var b = jar(
            root,
            "b.jar",
            List.of(b1),
            Map.of(
                b1.entrypoint(),
                source(b1.entrypoint(), "p.add(\"start\");", "", "")
            )
        );
        result(runtime.installAll(Map.of(A, a, B, b)), REJECTED);
        assertTrue(probe.calls.isEmpty());
        assertTrue(runtime.snapshots().isEmpty());
    }

    @Test
    void incompatibleAndMalformedCandidateDoNotTouchActiveGeneration() throws Exception {
        result(runtime.install(A, provider("a.jar", "1.0.0", "one", "")), SUCCESS);
        result(runtime.install(B, consumer("b.jar", "[1.0.0,2.0.0)")), SUCCESS);
        var old = snap(A).generation();
        var dependent = snap(B).generation();
        result(runtime.update(A, provider("a2.jar", "2.0.0", "bad", "")), REJECTED);
        assertEquals(old, snap(A).generation());
        assertEquals(dependent, snap(B).generation());
        var bad = Files.writeString(root.resolve("broken.jar"), "not a jar");
        assertFalse(runtime.update(A, bad).successful());
        assertEquals(old, snap(A).generation());
        assertFalse(probe.calls.contains("stop-one"));
    }

    @Test
    void failedStartupRestoresOldArchivesIncludingConsumer() throws Exception {
        result(runtime.install(A, provider("a.jar", "1.0.0", "one", "")), SUCCESS);
        result(runtime.install(B, consumer("b.jar", "*")), SUCCESS);
        var old = snap(A);
        var dependent = snap(B);
        result(
            runtime.update(
                A,
                provider(
                    "a2.jar",
                    "2.0.0",
                    "bad",
                    "throw new IllegalStateException(\"candidate failed\");"
                )
            ),
            ROLLED_BACK
        );
        assertEquals(old.sha256(), snap(A).sha256());
        assertNotEquals(old.generation(), snap(A).generation());
        assertNotEquals(dependent.generation(), snap(B).generation());
        assertEquals(1, events.subscriptionCount());
        events.publish(new RuntimeProbe.Ping());
        assertEquals("event-one", probe.calls.getLast());
        assertTrue(probe.calls.contains("close-bad"));
        assertFalse(probe.calls.contains("event-bad"));
        assertEquals(ExtensionState.ACTIVE, snap(B).state());
        try (var paths = Files.walk(root.resolve("stage"))) {
            assertEquals(2, paths.filter(Files::isRegularFile).count());
        }
    }

    @Test
    void failedActivatedHookDrainsWorkBeforeRollback() throws Exception {
        result(runtime.install(A, provider("a.jar", "1.0.0", "old", "")), SUCCESS);
        var candidate = single(
            root,
            "next.jar",
            spec("demo:a", "2.0.0", "fixture.Main"),
            "c.own(\"resource\", () -> p.add(\"close-new\"));",
            """
                s.schedule(Duration.ofHours(2), token -> { p.add("late"); return null; });
                throw new IllegalStateException("activated failed");
                """,
            "p.add(\"stop-new\");"
        );
        result(runtime.update(A, candidate), ROLLED_BACK);
        assertEquals(0, timers.outstanding());
        assertTrue(probe.calls.contains("close-new"));
        assertFalse(probe.calls.contains("late"));
        assertEquals(ExtensionState.ACTIVE, snap(A).state());
    }

    @Test
    void nonCooperativeTaskBlocksForceAndRetryRetiresSafely() throws Exception {
        var jar = single(
            root,
            "a.jar",
            spec("demo:a", "1.0.0", "fixture.Main"),
            "c.own(\"resource\", () -> p.add(\"closed\")); c.session().subscribe(RuntimeProbe.Ping.class, e -> p.add(\"event\"));",
            "s.execute(token -> { check(); p.block(); return null; });",
            "p.add(\"stop\");"
        );
        result(runtime.install(A, jar), SUCCESS);
        assertTrue(probe.entered.await(5, TimeUnit.SECONDS));
        var generation = snap(A).generation();
        result(runtime.forceDeactivate(A), BLOCKED);
        var blocked = snap(A);
        assertEquals(ExtensionState.BLOCKED, blocked.state());
        assertEquals(generation, blocked.generation());
        assertEquals(1, blocked.openLoaderLeases());
        assertEquals(1, blocked.activations().getFirst().tasks());
        assertFalse(probe.calls.contains("closed"));
        assertFalse(probe.calls.contains("stop"));
        assertEquals(0, events.subscriptionCount());
        events.publish(new RuntimeProbe.Ping());
        assertFalse(probe.calls.contains("event"));
        result(runtime.reload(A), REJECTED);
        probe.release.countDown();
        until(() -> work.snapshot().active() == 0);
        result(runtime.forceDeactivate(A), SUCCESS);
        assertNull(snap(A).generation());
        assertEquals(List.of("stop", "closed"), probe.calls);
    }

    @Test
    void inFlightEventBlocksUnloadButNewEventsAreDetached() throws Exception {
        var jar = single(
            root,
            "a.jar",
            spec("demo:a", "1.0.0", "fixture.Main"),
            "c.session().subscribe(RuntimeProbe.Ping.class, e -> { p.add(\"event\"); p.block(); }); c.own(\"r\", () -> p.add(\"closed\"));",
            "",
            ""
        );
        result(runtime.install(A, jar), SUCCESS);
        var dispatch = Thread.ofVirtual().start(() -> events.publish(new RuntimeProbe.Ping()));
        try {
            assertTrue(probe.entered.await(5, TimeUnit.SECONDS));
            result(runtime.unload(A, false), BLOCKED);
            assertEquals(1, snap(A).activations().getFirst().callbacks());
            events.publish(new RuntimeProbe.Ping());
            assertEquals(List.of("event"), probe.calls);
        } finally {
            probe.release.countDown();
            dispatch.join();
        }
        result(runtime.unload(A, false), SUCCESS);
        assertEquals(List.of("event", "closed"), probe.calls);
    }

    @Test
    void throwingStopQuarantinesEvenAfterOwnedResourcesClose() throws Exception {
        // A permanently blocked URLClassLoader intentionally keeps its JAR open. Do not ask
        // JUnit to delete it while still open (Windows denies this). Use a process temp directory.
        result(runtime.shutdown(), SUCCESS);
        var quarantine = Files.createTempDirectory("meteor-runtime-quarantine-");
        quarantine.toFile().deleteOnExit();
        runtime = new ExtensionRuntime(
            new JarExtensionLoader(quarantine, LoaderLimits.defaults()),
            LoadEnvironment.standalone(MeteorVersion.parse("4.0.0")),
            root.resolve("data"),
            work,
            timers,
            events,
            host,
            new RuntimeOptions(Duration.ofMillis(250), LifecycleTimeouts.DEFAULT)
        );
        var jar = single(
            root,
            "a.jar",
            spec("demo:a", "1.0.0", "fixture.Main"),
            "c.own(\"resource\", () -> p.add(\"closed\"));",
            "",
            "throw new IllegalStateException(\"unproven stop\");"
        );
        result(runtime.install(A, jar), SUCCESS);
        result(runtime.forceDeactivate(A), BLOCKED);
        assertEquals(List.of("closed"), probe.calls);
        assertEquals(1, snap(A).openLoaderLeases());
        result(runtime.forceDeactivate(A), BLOCKED);
        assertNotNull(snap(A).generation());
        assertEquals(ExtensionState.BLOCKED, snap(A).state());
        try (var paths = Files.walk(quarantine)) {
            paths.sorted(Comparator.comparingInt(Path::getNameCount))
                .forEach(p -> p.toFile().deleteOnExit());
        }
    }

    @Test
    void timersAndTasksRetireAndAdminCallsFromCallbacksAreBusy() throws Exception {
        AtomicReference<OperationReport> callback = new AtomicReference<>();
        probe.admin = () -> callback.set(runtime.reload(A));
        var jar = single(
            root,
            "a.jar",
            spec("demo:a", "1.0.0", "fixture.Main"),
            "",
            """
                s.execute(token -> { check(); p.admin.run(); return null; });
                s.repeat(Duration.ZERO, Duration.ofMillis(10), RepeatMode.FIXED_DELAY, token -> { check(); p.add("tick"); return null; });
                s.schedule(Duration.ofHours(1), token -> { p.add("late"); return null; });
                """,
            ""
        );
        result(runtime.install(A, jar), SUCCESS);
        until(() -> callback.get() != null && probe.calls.contains("tick"));
        result(callback.get(), BUSY);
        result(runtime.disable(A, false), SUCCESS);
        int count = probe.calls.size();
        Thread.sleep(50);
        assertEquals(count, probe.calls.size());
        assertEquals(0, timers.outstanding());
        assertFalse(probe.calls.contains("late"));
    }

    @Test
    void artifactWithTwoEntrypointsSharesGenerationAndRetiresInOrder() throws Exception {
        var provider = spec("demo:a", "1.0.0", "fixture.Main");
        var consumer = spec("demo:b", "1.0.0", "fixture.Consumer", dep("demo:a", "*", false));
        var jar = jar(
            root,
            "group.jar",
            List.of(consumer, provider),
            Map.of(
                "fixture.Main",
                source(
                    "fixture.Main",
                    "p.add(\"start-a\"); c.provide(RuntimeProbe.Value.class, () -> \"A\");",
                    "",
                    "p.add(\"stop-a\");"
                ),
                "fixture.Consumer",
                source(
                    "fixture.Consumer",
                    "p.add(\"start-\" + c.find(RuntimeProbe.Value.class).orElseThrow().value().toLowerCase() + \"-consumer\");",
                    "",
                    "p.add(\"stop-b\");"
                )
            )
        );
        result(runtime.install(A, jar), SUCCESS);
        assertEquals(2, snap(A).openLoaderLeases());
        assertEquals(2, snap(A).activations().size());
        result(runtime.unload(A, false), SUCCESS);
        assertEquals(List.of("start-a", "start-a-consumer", "stop-b", "stop-a"), probe.calls);
    }

    @Test
    void missingDependenciesDuplicateIdsAndCyclesAreRejected() throws Exception {
        result(runtime.install(B, consumer("b.jar", "*")), REJECTED);
        var a = spec("demo:a", "1.0.0", "fixture.Main", dep("demo:b", "*", false));
        var b = spec("demo:b", "1.0.0", "fixture.Consumer", dep("demo:a", "*", false));
        var cycle = jar(
            root,
            "cycle.jar",
            List.of(a, b),
            Map.of(
                a.entrypoint(),
                source(a.entrypoint(), "", "", ""),
                b.entrypoint(),
                source(b.entrypoint(), "", "", "")
            )
        );
        result(runtime.install(A, cycle), REJECTED);
        result(runtime.install(A, provider("a.jar", "1.0.0", "one", "")), SUCCESS);
        result(runtime.install(B, provider("dup.jar", "1.0.0", "duplicate", "")), REJECTED);
        assertEquals(1, runtime.snapshots().size());
    }

    @Test
    void optionalDependencyCanBeBoundOnExplicitReload() throws Exception {
        var b = single(
            root,
            "b.jar",
            spec("demo:b", "1.0.0", "fixture.Consumer", dep("demo:a", "*", true)),
            "p.add(c.find(RuntimeProbe.Value.class).map(RuntimeProbe.Value::value).orElse(\"absent\"));",
            "",
            ""
        );
        result(runtime.install(B, b), SUCCESS);
        assertEquals(Set.of(), snap(B).boundArtifacts());
        var oldB = snap(B).generation();
        result(runtime.install(A, provider("a.jar", "1.0.0", "one", "")), SUCCESS);
        assertEquals(oldB, snap(B).generation());
        result(runtime.reload(B), SUCCESS);
        assertEquals(Set.of(A), snap(B).boundArtifacts());
        assertEquals("one", probe.calls.getLast());
    }

    @Test
    void declaredRestartPolicyPreventsOrdinaryReloadButAllowsExplicitForce() throws Exception {
        var descriptor = descriptor(
            "demo:a",
            "1.0.0",
            "fixture.Main",
            List.of(),
            ReloadPolicy.RESTART_REQUIRED
        );
        var jar = single(root, "a.jar", descriptor, "", "", "");
        result(runtime.install(A, jar), SUCCESS);
        result(runtime.reload(A), REJECTED);
        result(runtime.disable(A, false), REJECTED);
        result(runtime.forceDeactivate(A), SUCCESS);
        assertEquals(ExtensionState.INACTIVE, snap(A).state());
    }

    @Test
    void blockedCandidateCanRecoverKnownGoodAfterTaskRetirement() throws Exception {
        result(runtime.install(A, provider("a.jar", "1.0.0", "old", "")), SUCCESS);
        var old = snap(A);
        var candidate = single(
            root,
            "next.jar",
            spec("demo:a", "2.0.0", "fixture.Main"),
            "c.own(\"resource\", () -> p.add(\"close-new\"));",
            """
                s.execute(token -> { p.block(); return null; });
                if (!p.entered.await(5, java.util.concurrent.TimeUnit.SECONDS)) throw new IllegalStateException("job not started");
                throw new IllegalStateException("activated failed with live job");
                """,
            ""
        );
        result(runtime.update(A, candidate), BLOCKED);
        assertEquals(Optional.of(A), runtime.pendingRecovery());
        assertNotEquals(old.sha256(), snap(A).sha256());
        assertFalse(probe.calls.contains("close-new"));
        result(runtime.recover(A), BLOCKED);
        probe.release.countDown();
        until(() -> work.snapshot().active() == 0);
        result(runtime.recover(A), SUCCESS);
        assertEquals(Optional.empty(), runtime.pendingRecovery());
        assertEquals(old.sha256(), snap(A).sha256());
        assertNotEquals(old.generation(), snap(A).generation());
        assertTrue(probe.calls.contains("close-new"));
        try (var paths = Files.walk(root.resolve("stage"))) {
            assertEquals(1, paths.filter(Files::isRegularFile).count());
        }
    }

    @Test
    void actualExportedTypeIdentityRebindsAcrossJarGenerations() throws Exception {
        var spec = descriptor(
            "demo:a",
            "1.0.0",
            "provider.Main",
            List.of(),
            ReloadPolicy.HOT_RELOAD,
            "provider.api"
        );
        var shared = "package provider.api; public interface Value { String value(); }";
        var first = jar(
            root,
            "provider.jar",
            List.of(spec),
            Map.of(
                "provider.api.Value",
                shared,
                "provider.Main",
                source(
                    "provider.Main",
                    "c.provide(provider.api.Value.class, () -> \"old\");",
                    "",
                    ""
                )
            )
        );
        var consumer = spec("demo:b", "1.0.0", "consumer.Main", dep("demo:a", "*", false, "provider.api"));
        var b = jar(
            root,
            "consumer.jar",
            List.of(consumer),
            Map.of(
                "consumer.Main",
                source(
                    "consumer.Main",
                    "var v=c.find(provider.api.Value.class).orElseThrow(); p.add(v.value()); "
                        + "if (provider.api.Value.class.getClassLoader()==getClass().getClassLoader()) throw new IllegalStateException(\"wrong class identity\");",
                    "",
                    ""
                )
            ),
            first
        );
        result(runtime.install(A, first), SUCCESS);
        result(runtime.install(B, b), SUCCESS);
        assertEquals("old", probe.calls.getLast());
        var next = descriptor(
            "demo:a",
            "2.0.0",
            "provider.Main",
            List.of(),
            ReloadPolicy.HOT_RELOAD,
            "provider.api"
        );
        var second = jar(
            root,
            "provider2.jar",
            List.of(next),
            Map.of(
                "provider.api.Value",
                shared,
                "provider.Main",
                source(
                    "provider.Main",
                    "c.provide(provider.api.Value.class, () -> \"new\");",
                    "",
                    ""
                )
            )
        );
        result(runtime.update(A, second), SUCCESS);
        assertEquals("new", probe.calls.getLast());
        assertEquals(Set.of(A), snap(B).boundArtifacts());
    }

    @Test
    void forceCascadeWithdrawsProviderButDoesNotCloseBelowBlockedConsumer() throws Exception {
        result(runtime.install(A, provider("a.jar", "1.0.0", "one", "")), SUCCESS);
        var jar = single(
            root,
            "b.jar",
            spec("demo:b", "1.0.0", "fixture.Consumer", dep("demo:a", "*", false)),
            "",
            "s.execute(token -> { p.block(); return null; });",
            ""
        );
        result(runtime.install(B, jar), SUCCESS);
        assertTrue(probe.entered.await(5, TimeUnit.SECONDS));
        result(runtime.forceDeactivate(A), BLOCKED);
        assertEquals(ExtensionState.BLOCKED, snap(A).state());
        assertEquals(ExtensionState.BLOCKED, snap(B).state());
        assertEquals(0, events.subscriptionCount());
        assertFalse(probe.calls.contains("close-one"));
        probe.release.countDown();
        until(() -> work.snapshot().active() == 0);
        result(runtime.forceDeactivate(A), SUCCESS);
        assertTrue(probe.calls.contains("close-one"));
    }

    @Test
    void managedWorkExposesScalarFailureAndNoCompletionStage() throws Exception {
        var jar = single(
            root,
            "a.jar",
            spec("demo:a", "1.0.0", "fixture.Main"),
            "",
            "p.managedWork = s.execute(token -> { throw new IllegalArgumentException(\"fixture error\"); });",
            ""
        );
        result(runtime.install(A, jar), SUCCESS);
        until(
            () -> probe.managedWork != null
                && probe.managedWork.snapshot().terminal()
                && probe.managedWork.snapshot().failure() != null
        );
        assertEquals(ManagedWork.State.FAILED, probe.managedWork.snapshot().state());
        assertEquals("java.lang.IllegalArgumentException", probe.managedWork.snapshot().failure());
        result(runtime.unload(A, false), SUCCESS);
        probe.managedWork = null;
    }

    @Test
    void retainedSubscriptionHandleIsDetachedAfterUnload() throws Exception {
        var jar = single(
            root,
            "a.jar",
            spec("demo:a", "1.0.0", "fixture.Main"),
            "p.subscription=c.session().subscribe(RuntimeProbe.Ping.class, e -> p.add(\"event\"));",
            "",
            ""
        );
        result(runtime.install(A, jar), SUCCESS);
        var subscription = probe.subscription;
        assertTrue(subscription.isActive());
        var id = subscription.id();
        result(runtime.unload(A, false), SUCCESS);
        assertFalse(subscription.isActive());
        assertEquals(id, subscription.id());
        subscription.close();
        events.publish(new RuntimeProbe.Ping());
        assertTrue(probe.calls.isEmpty());
    }

    @Test
    void startCannotAdmitWorkBeforeSuccessfulActivation() throws Exception {
        var jar = single(
            root,
            "a.jar",
            spec("demo:a", "1.0.0", "fixture.Main"),
            "c.session().execute(() -> p.add(\"ran\"));",
            "",
            ""
        );
        result(runtime.install(A, jar), FAILED);
        assertFalse(probe.calls.contains("ran"));
        assertNull(snap(A));
    }
}
