package me.blueslime.meteor.commands.runtime;

import me.blueslime.meteor.commands.api.*;
import me.blueslime.meteor.commands.runtime.extensions.ExtensionCommands;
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
import me.blueslime.meteor.platforms.scheduler.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.ToolProvider;
import java.io.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.jar.*;

import static org.junit.jupiter.api.Assertions.*;

public class CommandExtensionTest {
    @TempDir
    Path root;
    static final NamespacedKey ART = NamespacedKey.parse("art:commands");
    static final NamespacedKey OWNER = NamespacedKey.parse("host:commands");

    public static final class Probe {
        public record Ping() implements Event {}

        public final List<String> calls = new CopyOnWriteArrayList<>();
        public final CountDownLatch entered = new CountDownLatch(1),
            release = new CountDownLatch(1);

        public void block() throws InterruptedException {
            entered.countDown();
            release.await();
        }
    }

    static class Native implements SchedulerDispatch {
        record Job(
            Runnable run,
            AtomicBoolean cancelled
        ) {}

        final List<Job> jobs = new CopyOnWriteArrayList<>();

        public boolean supports(ExecutionTarget target, ScheduleDelay delay) {
            return target.kind() == ExecutionTarget.Kind.ENTITY;
        }

        public boolean isOn(ExecutionTarget target) {
            return false;
        }

        public Ticket dispatch(
            ExecutionTarget t,
            ScheduleDelay d,
            Runnable run,
            Consumer<Throwable> reject
        ) {
            var job = new Job(run, new AtomicBoolean());
            jobs.add(job);
            return () -> job.cancelled().set(true);
        }
    }

    static final class Source implements CommandSource {
        final ExecutionTarget target = ExecutionTarget.entity(UUID.randomUUID());

        public String identity() {
            return "entity";
        }

        public Kind kind() {
            return Kind.PLAYER;
        }

        public boolean hasPermission(String permission) {
            return true;
        }

        public Optional<ExecutionTarget> affinity() {
            return Optional.of(target);
        }
    }

    private Path jar(String version, boolean blocking) throws Exception {
        var source = Files.createDirectories(root.resolve("src" + version + "/fixture"))
            .resolve("Commands.java");
        var classes = Files.createDirectories(root.resolve("classes" + version));
        Files.writeString(
            source,
            """
                package fixture;
                import me.blueslime.meteor.commands.api.*;
                import me.blueslime.meteor.commands.runtime.extensions.ExtensionCommands;
                import me.blueslime.meteor.commands.runtime.CommandExtensionTest.Probe;
                import me.blueslime.meteor.core.api.NamespacedKey;
                import me.blueslime.meteor.extensions.api.*;
                import java.util.List;
                public class Commands implements Extension {
                    Probe probe;
                    void check() {
                        if(getClass().getClassLoader()!=Thread.currentThread().getContextClassLoader())
                            throw new IllegalStateException("wrong command TCCL");
                    }
                    public void start(ExtensionContext context){
                        check();probe=context.require(Probe.class);
                        probe.calls.add("start-%s");
                        context.own("close",()->{check();probe.calls.add("close-%s");});
                        context.session().subscribe(Probe.Ping.class,event->{check();probe.calls.add("ping-%s");});
                    }
                    public void activated(ExtensionSession session) {
                        check();
                        var scope=ExtensionCommands.open(session,session.require(CommandService.class));
                        var key=ArgumentKey.of("value",String.class);
                        var parser=new ArgumentType<String>(){
                            public String parse(String text){check();probe.calls.add("parse-"+text);return text;}
                            public List<String> suggest(CommandSource source,ArgumentValues values,String prefix){check();return List.of("suggested");}
                        };
                        var node=CommandNode.literal("meteor").aliases("m").executes(
                            %s ? CommandExecution.source():CommandExecution.caller(),
                            context->{check();probe.calls.add("handle-%s-"+context.argument(key));
                                if(%s)probe.block();return CommandResult.success("v%s");},
                            Argument.required(key,parser)).build();
                        scope.register(new CommandDefinition(NamespacedKey.parse("demo:meteor"),node));
                    }
                    public void stop(ExtensionContext context){check();probe.calls.add("stop-%s");}
                }
                """
                .formatted(
                    version,
                    version,
                    version,
                    blocking,
                    version,
                    blocking,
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
            MeteorIdentity.of("demo:command-extension", version),
            "fixture.Commands",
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
        var jar = root.resolve("commands-" + version + ".jar");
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
    void realExtensionRoutesWithdrawAndBlockUnloadUntilNativeHandlerRetires() throws Exception {
        var nativeAdapter = new Native();
        var probe = new Probe();
        var source = new Source();
        try (var workers = TaskExecutor.io("command-extension", TaskLimits.of(4, 16));
            var timers = new TimerScheduler("command-extension", workers, TimerLimits.of(16));
            var bus = new EventBus();
            var host = new ServiceContainer();
            var scheduler = new ManagedPlatformScheduler(nativeAdapter, SchedulerLimits.of(12, 12));
            var commands = new CommandRuntime(scheduler, CommandLimits.defaults())) {
            host.register(Probe.class, probe);
            host.register(CommandService.class, commands);
            var env = new LoadEnvironment(
                "standalone",
                MeteorVersion.parse("4.0.0"),
                getClass().getClassLoader(),
                Set.of("me.blueslime.meteor.commands.runtime"),
                List.of(),
                List.of()
            );
            var extensions = new ExtensionRuntime(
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
                var installed = extensions.install(ART, jar("1.0.0", true));
                assertTrue(installed.successful(), installed.toString());
                var first = extensions.snapshots().get(ART).generation();
                assertEquals(
                    List.of("suggested"),
                    commands.suggest(source, "meteor s").stream()
                        .map(CommandSuggestion::replacement)
                        .toList()
                );
                var active = commands.dispatch(source, "/m first");
                var queued = commands.dispatch(source, "meteor second");
                assertEquals(2, nativeAdapter.jobs.size());
                var restored = new AtomicBoolean();
                thread = Thread.ofPlatform()
                    .start(
                        () -> {
                            var before = Thread.currentThread().getContextClassLoader();
                            nativeAdapter.jobs.getFirst().run().run();
                            restored.set(
                                before == Thread.currentThread()
                                    .getContextClassLoader()
                            );
                        }
                    );
                assertTrue(probe.entered.await(3, TimeUnit.SECONDS));
                bus.publish(new Probe.Ping());
                var blocked = extensions.unload(ART, false);
                assertEquals(
                    OperationReport.Outcome.BLOCKED,
                    blocked.outcome(),
                    blocked.toString()
                );
                assertEquals(ExtensionState.BLOCKED, extensions.snapshots().get(ART).state());
                assertTrue(commands.routes().routes().isEmpty());
                assertTrue(commands.suggest(source, "m").isEmpty());
                assertEquals(
                    CommandStatus.UNKNOWN_COMMAND,
                    commands.dispatch(source, "m next").toCompletableFuture().join().status()
                );
                assertEquals(
                    CommandStatus.CANCELLED,
                    queued.toCompletableFuture().get(3, TimeUnit.SECONDS).status()
                );
                assertTrue(nativeAdapter.jobs.get(1).cancelled().get());
                nativeAdapter.jobs.get(1).run().run();
                assertFalse(probe.calls.contains("handle-1.0.0-second"));
                assertFalse(probe.calls.contains("close-1.0.0"));
                assertEquals(0, bus.subscriptionCount());
                assertFalse(active.toCompletableFuture().isDone());
                probe.release.countDown();
                thread.join(3000);
                assertTrue(restored.get());
                assertEquals(
                    CommandStatus.CANCELLED,
                    active.toCompletableFuture().get(3, TimeUnit.SECONDS).status()
                );
                assertTrue(extensions.unload(ART, false).successful());
                assertTrue(probe.calls.contains("close-1.0.0"));
                var updated = extensions.install(ART, jar("2.0.0", false));
                assertTrue(updated.successful(), updated.toString());
                assertNotEquals(first, extensions.snapshots().get(ART).generation());
                assertEquals(
                    List.of("v2.0.0"),
                    commands.dispatch(source, "m new").toCompletableFuture().join().messages()
                );
                assertTrue(probe.calls.contains("handle-2.0.0-new"));
            } finally {
                probe.release.countDown();
                if (thread != null) {
                    thread.join(3000);
                }
                extensions.shutdown();
            }
        }
    }
}
