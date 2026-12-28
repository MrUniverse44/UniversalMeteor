package me.blueslime.meteor.standalone.commands;

import me.blueslime.meteor.commands.api.*;
import me.blueslime.meteor.commands.runtime.extensions.ExtensionCommands;
import me.blueslime.meteor.container.api.ServiceResolver;
import me.blueslime.meteor.core.api.*;
import me.blueslime.meteor.core.concurrency.TaskBody;
import me.blueslime.meteor.core.events.Event;
import me.blueslime.meteor.core.lifecycle.LifecycleContext;
import me.blueslime.meteor.core.lifecycle.LifecycleTimeouts;
import me.blueslime.meteor.core.time.RepeatMode;
import me.blueslime.meteor.extensions.api.*;
import me.blueslime.meteor.extensions.loader.LoaderLimits;
import me.blueslime.meteor.extensions.runtime.RuntimeOptions;
import me.blueslime.meteor.platforms.api.PlatformState;
import me.blueslime.meteor.platforms.api.scheduler.PlatformScheduler;
import me.blueslime.meteor.platforms.runtime.extensions.ExtensionPlatformScope;
import me.blueslime.meteor.standalone.core.*;
import me.blueslime.meteor.standalone.extensions.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import javax.tools.ToolProvider;
import java.io.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.jar.*;
import static org.junit.jupiter.api.Assertions.*;

public class StandaloneIntegrationTest {
    @TempDir
    Path root;
    static final NamespacedKey ART = NamespacedKey.parse("art:demo");
    static final NamespacedKey PROBE = NamespacedKey.parse("test:probe");

    public static final class Probe {
        public record Ping() implements Event {}

        public final List<String> calls = new CopyOnWriteArrayList<>();
        public final CountDownLatch entered = new CountDownLatch(1),
            release = new CountDownLatch(1),
            async = new CountDownLatch(2);
        public final AtomicReference<Path> directory = new AtomicReference<>();

        public void block() throws InterruptedException {
            entered.countDown();
            release.await();
        }
    }

    private Path jar(String version, boolean blocking) throws Exception {
        var sources = Files.createDirectories(root.resolve("src-" + version + "/fixture"));
        var source = sources.resolve("Standalone.java");
        var classes = Files.createDirectories(root.resolve("classes-" + version));
        Files.writeString(
            source,
            """
                package fixture;
                import me.blueslime.meteor.extensions.api.*;
                import me.blueslime.meteor.commands.api.*;
                import me.blueslime.meteor.commands.runtime.extensions.ExtensionCommands;
                import me.blueslime.meteor.platforms.api.scheduler.*;
                import me.blueslime.meteor.platforms.runtime.extensions.ExtensionPlatformScope;
                import me.blueslime.meteor.standalone.commands.StandaloneIntegrationTest.Probe;
                import me.blueslime.meteor.core.api.NamespacedKey;
                import java.nio.file.Files;
                import java.time.Duration;
                public class Standalone implements Extension {
                    Probe probe;
                    void check(){if(getClass().getClassLoader()!=Thread.currentThread().getContextClassLoader())
                        throw new IllegalStateException("incorrect extension generation TCCL");}
                    public void start(ExtensionContext context)throws Exception{
                        check();probe=context.require(Probe.class);probe.calls.add("start-%s");
                        probe.directory.set(context.dataDirectory());
                        var file=context.dataDirectory().resolve("persistent.txt");
                        if(!Files.exists(file))Files.writeString(file,"preserved");
                        context.own("resource",()->{check();probe.calls.add("close-%s");});
                        context.session().subscribe(Probe.Ping.class,event->{check();probe.calls.add("event-%s");});
                    }
                    public void activated(ExtensionSession session)throws Exception{
                        check();
                        var scope=ExtensionCommands.open(session,session.require(CommandService.class));
                        var key=ArgumentKey.of("text",String.class);
                        var node=CommandNode.literal("plugin").aliases("p").executes(CommandExecution.source(),context->{
                            check();probe.calls.add("handle-%s-"+context.argument(key));
                            if(%s)probe.block();return CommandResult.success("v%s:"+context.argument(key));
                        },Argument.greedy(key,true)).build();
                        scope.register(new CommandDefinition(NamespacedKey.parse("demo:plugin"),node));
                        var platform=ExtensionPlatformScope.open(session,session.require(PlatformScheduler.class));
                        platform.submit(ExecutionTarget.async(),token->{check();if(!Thread.currentThread().isVirtual())throw new AssertionError("not virtual");
                            probe.calls.add("async-%s");probe.async.countDown();return null;});
                        platform.repeat(ExecutionTarget.global(),ScheduleDelay.wallTime(Duration.ofDays(1)),ScheduleDelay.wallTime(Duration.ofDays(1)),
                            ()->probe.calls.add("unexpected-repeat"));
                    }
                    public void stop(ExtensionContext context){check();probe.calls.add("stop-%s");}
                }
                """
                .formatted(
                    version,
                    version,
                    version,
                    version,
                    blocking,
                    version,
                    version,
                    version
                )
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
            CommandService.class,
            ExtensionCommands.class,
            Probe.class
        )) {
            cp.add(
                Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI())
                    .toString()
            );
        }
        var errors = new ByteArrayOutputStream();
        int code = ToolProvider.getSystemJavaCompiler()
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
            );
        assertEquals(0, code, errors.toString());
        var descriptor = new ExtensionDescriptor(
            MeteorIdentity.of("demo:plugin", version),
            "fixture.Standalone",
            VersionRange.any(),
            0,
            Set.of("standalone"),
            Set.of(),
            List.of(),
            List.of(),
            List.of(),
            "",
            "",
            ReloadPolicy.HOT_RELOAD
        );
        var jar = Files.createDirectories(root.resolve("extensions"))
            .resolve("plugin-" + version + ".jar");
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
    void actualHostBootstrapExtensionUpdateConsoleAndBlockedShutdown() throws Exception {
        var firstJar = jar("1.0.0", false);
        var secondJar = jar("2.0.0", true);
        var probe = new Probe();
        var provider = StandaloneFeature.of(
            PROBE,
            ctx -> new StandaloneFeature.Session() {
                public void start() {
                    ctx.services().register(Probe.class, probe);
                }
            }
        );
        var options = new StandaloneExtensions.Options(
            Map.of(ART, firstJar.getFileName()),
            Set.of("me.blueslime.meteor.standalone.commands"),
            LoaderLimits.defaults(),
            new RuntimeOptions(Duration.ofMillis(80), LifecycleTimeouts.DEFAULT)
        );
        var host = StandaloneHost.builder(MeteorIdentity.of("example:standalone", "1.0.0"), root)
            .feature(
                StandaloneExtensions.feature(options, StandaloneCommands.ID, PROBE)
            )
            .feature(provider)
            .feature(StandaloneCommands.feature())
            .build();
        host.start();
        var context = host.context();
        var manager = host.services().require(StandaloneExtensionManager.class);
        var commands = host.services().require(CommandService.class);
        var console = host.services().require(StandaloneConsole.class);
        var source = ConsoleSource.localAdministrator("local");
        try {
            assertEquals(PlatformState.RUNNING, host.state());
            assertTrue(Files.isRegularFile(root.resolve("meteor.yml")));
            var generation = manager.snapshots().get(ART).generation();
            var first = console.dispatch(source, "p hello world")
                .toCompletableFuture()
                .get(3, TimeUnit.SECONDS);
            assertEquals(List.of("v1.0.0:hello world"), first.messages());
            var data = probe.directory.get();
            assertEquals("preserved", Files.readString(data.resolve("persistent.txt")));
            host.events().publish(new Probe.Ping());
            assertTrue(probe.calls.contains("event-1.0.0"));
            var updated = manager.update(ART, secondJar.getFileName());
            assertTrue(updated.successful(), updated.toString());
            assertNotEquals(generation, manager.snapshots().get(ART).generation());
            assertEquals(data, probe.directory.get());
            assertTrue(probe.calls.contains("close-1.0.0"));
            host.events().publish(new Probe.Ping());
            assertTrue(probe.calls.contains("event-2.0.0"));
            assertTrue(probe.async.await(3, TimeUnit.SECONDS));
            var active = console.dispatch(source, "plugin active");
            assertTrue(probe.entered.await(3, TimeUnit.SECONDS));
            var queued = console.dispatch(source, "plugin queued");
            assertThrows(StandaloneShutdownException.class, host::close);
            assertEquals(PlatformState.BLOCKED, host.state());
            assertTrue(commands.routes().routes().isEmpty());
            assertEquals(
                CommandStatus.CANCELLED,
                queued.toCompletableFuture().get(3, TimeUnit.SECONDS).status()
            );
            assertFalse(probe.calls.contains("handle-2.0.0-queued"));
            assertFalse(probe.calls.contains("close-2.0.0"));
            assertSame(probe, context.services().require(Probe.class));
            assertFalse(active.toCompletableFuture().isDone());
            probe.release.countDown();
            assertEquals(
                CommandStatus.CANCELLED,
                active.toCompletableFuture().get(3, TimeUnit.SECONDS).status()
            );
        } finally {
            probe.release.countDown();
            host.close();
        }
        assertEquals(PlatformState.STOPPED, host.state());
        assertTrue(probe.calls.contains("close-2.0.0"));
        assertFalse(probe.calls.contains("unexpected-repeat"));
        assertTrue(Files.isRegularFile(firstJar));
        assertTrue(Files.isRegularFile(secondJar));
        assertEquals(
            "preserved",
            Files.readString(probe.directory.get().resolve("persistent.txt"))
        );
        try (var dirs = Files.list(root.resolve(".meteor-stage"))) {
            assertEquals(0, dirs.count());
        }
    }
}
