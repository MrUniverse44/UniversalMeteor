package me.blueslime.meteor.platforms.runtime;

import me.blueslime.meteor.container.api.ServiceResolver;
import me.blueslime.meteor.container.runtime.ServiceContainer;
import me.blueslime.meteor.core.api.*;
import me.blueslime.meteor.core.concurrency.*;
import me.blueslime.meteor.core.events.*;
import me.blueslime.meteor.core.lifecycle.*;
import me.blueslime.meteor.core.time.*;
import me.blueslime.meteor.extensions.api.*;
import me.blueslime.meteor.extensions.loader.*;
import me.blueslime.meteor.extensions.runtime.*;
import me.blueslime.meteor.platforms.api.scheduler.*;
import me.blueslime.meteor.platforms.runtime.extensions.ExtensionPlatformScope;
import me.blueslime.meteor.platforms.scheduler.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.ToolProvider;
import java.io.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import java.util.jar.*;

import static org.junit.jupiter.api.Assertions.*;

public class PlatformExtensionTest {
    @TempDir
    Path root;
    static final NamespacedKey ID = NamespacedKey.parse("art:native");

    public static final class Probe {
        public record Ping() implements Event {}

        public final List<String> calls = new CopyOnWriteArrayList<>();
        public final CountDownLatch entered = new CountDownLatch(1),
            release = new CountDownLatch(1);
        public final UUID entity = UUID.randomUUID();

        public void block() throws InterruptedException {
            entered.countDown();
            release.await();
        }
    }

    static final class NativeDispatch implements SchedulerDispatch {
        record Queued(
            Runnable run,
            boolean[] cancelled
        ) {}

        final List<Queued> queue = new CopyOnWriteArrayList<>();

        @Override
        public boolean supports(ExecutionTarget target, ScheduleDelay delay) {
            return target.kind() == ExecutionTarget.Kind.ENTITY;
        }

        @Override
        public boolean isOn(ExecutionTarget target) {
            return false;
        }

        @Override
        public Ticket dispatch(
            ExecutionTarget target,
            ScheduleDelay delay,
            Runnable callback,
            Consumer<Throwable> reject
        ) {
            var entry = new Queued(callback, new boolean[1]);
            queue.add(entry);
            return () -> entry.cancelled()[0] = true;
        }
    }

    private Path jar(String version, boolean active) throws Exception {
        var source = Files.createDirectories(root.resolve("src" + version + "/fixture"))
            .resolve("Native.java");
        var classes = Files.createDirectories(root.resolve("classes" + version));
        Files.writeString(
            source,
            """
                package fixture;
                import me.blueslime.meteor.extensions.api.*;
                import me.blueslime.meteor.platforms.api.scheduler.*;
                import me.blueslime.meteor.platforms.runtime.extensions.ExtensionPlatformScope;
                import me.blueslime.meteor.platforms.runtime.PlatformExtensionTest.Probe;
                public class Native implements Extension {
                    Probe probe;
                    void check() {
                        if (getClass().getClassLoader() != Thread.currentThread().getContextClassLoader())
                            throw new IllegalStateException("incorrect extension context");
                    }
                    public void start(ExtensionContext context) {
                        check();
                        probe=context.require(Probe.class);
                        probe.calls.add("start-%s");
                        context.own("resource", () -> { check(); probe.calls.add("close-%s"); });
                        context.session().subscribe(Probe.Ping.class,e->{check();probe.calls.add("event-%s");});
                    }
                    public void activated(ExtensionSession session) {
                        if (%s) {
                            var scope=ExtensionPlatformScope.open(session,session.require(PlatformScheduler.class));
                            var target=ExecutionTarget.entity(probe.entity);
                            scope.submit(target,c->{check();probe.calls.add("running");probe.block();return null;});
                            scope.schedule(target,ScheduleDelay.ticks(100),c->{probe.calls.add("late");return null;});
                            scope.repeat(target,ScheduleDelay.ticks(5),ScheduleDelay.ticks(5),()->probe.calls.add("repeat"));
                        }
                    }
                    public void stop(ExtensionContext context) {check();probe.calls.add("stop-%s");}
                }
                """
                .formatted(version, version, version, active, version)
        );
        var cp = new LinkedHashSet<String>();
        for (Class<?> type : List.of(
            Extension.class,
            ServiceResolver.class,
            NamespacedKey.class,
            LifecycleContext.class,
            TaskBody.class,
            Event.class,
            RepeatMode.class,
            PlatformScheduler.class,
            ExtensionPlatformScope.class,
            Probe.class
        )) {
            cp.add(
                Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI())
                    .toString()
            );
        }
        var errors = new ByteArrayOutputStream();
        assertEquals(
            0,
            ToolProvider.getSystemJavaCompiler()
                .run(
                    null,
                    errors,
                    errors,
                    "--release",
                    "25",
                    "-proc:none",
                    "-cp",
                    String.join(File.pathSeparator, cp),
                    "-d",
                    classes.toString(),
                    source.toString()
                ),
            errors.toString()
        );
        var descriptor = new ExtensionDescriptor(
            MeteorIdentity.of("demo:native", version),
            "fixture.Native",
            VersionRange.any(),
            0,
            Set.of(),
            Set.of(),
            List.of(),
            List.of(),
            List.of(),
            "",
            "",
            ReloadPolicy.HOT_RELOAD
        );
        var jar = root.resolve("native-" + version + ".jar");
        try (var out = new JarOutputStream(Files.newOutputStream(jar));
            var walk = Files.walk(classes)) {
            for (var file : walk.filter(Files::isRegularFile).toList()) {
                out.putNextEntry(
                    new JarEntry(
                        classes.relativize(file)
                            .toString()
                            .replace(File.separatorChar, '/')
                    )
                );
                out.write(Files.readAllBytes(file));
                out.closeEntry();
            }
            out.putNextEntry(new JarEntry(ExtensionDescriptorCodec.RESOURCE));
            out.write(ExtensionDescriptorCodec.encode(List.of(descriptor)));
            out.closeEntry();
        }
        return jar;
    }

    @Test
    void hotUnloadCancelsNativeScopeUnsubscribesAndBlocksUntilCallbackExits() throws Exception {
        var nativeAdapter = new NativeDispatch();
        var probe = new Probe();
        try (var workers = TaskExecutor.io("native-test", TaskLimits.of(4, 16));
            var timers = new TimerScheduler("native-test", workers, TimerLimits.of(16));
            var bus = new EventBus();
            var host = new ServiceContainer();
            var scheduler = new ManagedPlatformScheduler(nativeAdapter, SchedulerLimits.of(10, 10))) {
            host.register(Probe.class, probe);
            host.register(PlatformScheduler.class, scheduler);
            var env = new LoadEnvironment(
                "standalone",
                MeteorVersion.parse("4.0.0"),
                getClass().getClassLoader(),
                Set.of("me.blueslime.meteor.platforms.runtime"),
                List.of(),
                List.of()
            );
            var runtime = new ExtensionRuntime(
                new JarExtensionLoader(root.resolve("stage"), LoaderLimits.defaults()),
                env,
                root.resolve("data"),
                workers,
                timers,
                bus,
                host,
                new RuntimeOptions(Duration.ofMillis(50), LifecycleTimeouts.DEFAULT)
            );
            Thread thread = null;
            try {
                var install = runtime.install(ID, jar("1.0.0", true));
                assertTrue(install.successful(), install.toString());
                assertEquals(3, nativeAdapter.queue.size());
                var first = runtime.snapshots().get(ID).generation();
                var originalContext = new java.util.concurrent.atomic.AtomicBoolean();
                thread = Thread.ofPlatform()
                    .start(
                        () -> {
                            var before = Thread.currentThread().getContextClassLoader();
                            nativeAdapter.queue.get(0).run.run();
                            originalContext.set(
                                before == Thread.currentThread()
                                    .getContextClassLoader()
                            );
                        }
                    );
                assertTrue(probe.entered.await(3, TimeUnit.SECONDS));
                bus.publish(new Probe.Ping());
                var blocked = runtime.unload(ID, false);
                assertEquals(
                    OperationReport.Outcome.BLOCKED,
                    blocked.outcome(),
                    blocked.toString()
                );
                assertEquals(ExtensionState.BLOCKED, runtime.snapshots().get(ID).state());
                assertEquals(0, bus.subscriptionCount());
                assertFalse(probe.calls.contains("close-1.0.0"));
                assertTrue(nativeAdapter.queue.get(1).cancelled()[0]);
                assertTrue(nativeAdapter.queue.get(2).cancelled()[0]);
                nativeAdapter.queue.get(1).run.run();
                nativeAdapter.queue.get(2).run.run();
                assertFalse(probe.calls.contains("late"));
                assertFalse(probe.calls.contains("repeat"));
                probe.release.countDown();
                thread.join(3000);
                assertTrue(originalContext.get());
                assertTrue(runtime.unload(ID, false).successful());
                assertTrue(probe.calls.contains("stop-1.0.0"));
                assertTrue(probe.calls.contains("close-1.0.0"));
                assertTrue(runtime.install(ID, jar("2.0.0", false)).successful());
                assertNotEquals(first, runtime.snapshots().get(ID).generation());
                bus.publish(new Probe.Ping());
                assertTrue(probe.calls.contains("event-2.0.0"));
                assertEquals(0, scheduler.outstanding());
            } finally {
                probe.release.countDown();
                if (thread != null) {
                    thread.join(3000);
                }
                runtime.shutdown();
            }
        }
    }
}
