import me.blueslime.meteor.container.runtime.ServiceContainer;
import me.blueslime.meteor.core.api.*;
import me.blueslime.meteor.core.concurrency.*;
import me.blueslime.meteor.core.events.EventBus;
import me.blueslime.meteor.core.time.*;
import me.blueslime.meteor.extensions.loader.*;
import me.blueslime.meteor.extensions.runtime.*;
import javax.tools.ToolProvider;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.function.Consumer;
import java.util.jar.*;
import static me.blueslime.meteor.extensions.runtime.OperationReport.Outcome.*;

/**
 * Integration across actual Maven JARs: JSR 269 -> indexed module JAR -> loader -> runtime. No
 * Bukkit/Paper stubs and no hand-written descriptor.
 */
class ExtensionRuntimeExample {
    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("meteor-extension-runtime-example-");
        var calls = new ArrayList<String>();
        var artifact = NamespacedKey.parse("example:motd");
        try (var container = new ServiceContainer();
            var worker = TaskExecutor.io("example", TaskLimits.of(4, 32));
            var timers = new TimerScheduler("example", worker, TimerLimits.of(16));
            var events = new EventBus();
            var runtime = new ExtensionRuntime(
                new JarExtensionLoader(
                    root.resolve("staged"),
                    LoaderLimits.defaults()
                ),
                LoadEnvironment.standalone(MeteorVersion.parse("4.0.0")),
                root.resolve("data"),
                worker,
                timers,
                events,
                container,
                RuntimeOptions.defaults()
            )) {

            container.register(Consumer.class, (Consumer<String>) calls::add);
            container.register(String.class, "prefix", "start:");
            Path incoming = compile(root, "1.0.0", "v1", "");
            expect(runtime.install(artifact, incoming), SUCCESS);
            var first = runtime.snapshots().get(artifact);
            compile(
                root,
                "2.0.0",
                "broken",
                "throw new IllegalStateException(\"candidate start failure\");"
            );
            expect(runtime.update(artifact, incoming), ROLLED_BACK);
            var rolledBack = runtime.snapshots().get(artifact);
            check(first.sha256().equals(rolledBack.sha256()), "Original archive restored");
            check(
                !first.generation().equals(rolledBack.generation()),
                "Rollback must use fresh loader"
            );
            compile(root, "2.1.0", "v2", "");
            expect(runtime.update(artifact, incoming), SUCCESS);
            expect(runtime.unload(artifact, false), SUCCESS);
            check(runtime.snapshots().isEmpty(), "Catalog empty after unload");
            check(events.subscriptionCount() == 0, "No listeners remain");
            check(
                container.find(String.class, "component").isEmpty(),
                "Module export must remain private to its generation"
            );
            check(
                calls.equals(
                    List.of(
                        "start:v1",
                        "stop:v1",
                        "close:v1",
                        "start:broken",
                        "stop:broken",
                        "close:broken",
                        "start:v1",
                        "stop:v1",
                        "close:v1",
                        "start:v2",
                        "stop:v2",
                        "close:v2"
                    )
                ),
                "Lifecycle order: " + calls
            );
            try (var files = Files.walk(root.resolve("staged"))) {
                check(files.noneMatch(Files::isRegularFile), "No staged JAR retained");
            }
            System.out.println(
                "Extension + container processors/runtime: generated index and service plan, v1, failed v2 rollback, fresh v1, v2.1, unload: OK"
            );
        } finally {
            try (var paths = Files.walk(root)) {
                for (var p : paths.sorted(Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(p);
                }
            }
        }
    }

    static void expect(OperationReport report, OperationReport.Outcome expected) {
        check(report.outcome() == expected, report.toString());
    }

    static void check(boolean value, String message) {
        if (!value) {
            throw new AssertionError(message);
        }
    }

    static Path compile(Path root, String version, String label, String fail) throws IOException {
        var build = Files.createTempDirectory(root, "compile-");
        var dir = Files.createDirectories(build.resolve("classes"));
        var source = build.resolve("Main.java");
        Files.writeString(
            source,
            """
                package sample;
                import me.blueslime.meteor.extensions.api.*;
                import me.blueslime.meteor.extensions.api.annotation.*;
                import java.util.function.Consumer;
                import me.blueslime.meteor.container.api.*;
                import me.blueslime.meteor.container.runtime.CompiledPlans;
                import me.blueslime.meteor.implementation.data.*;
                @MeteorExtension(id="example:motd",version="%s",reload=ReloadPolicy.HOT_RELOAD)
                public class Main implements Extension {
                    Consumer<String> log;
                    @SuppressWarnings("unchecked") public void start(ExtensionContext c) {
                        log=(Consumer<String>) c.find(Consumer.class).orElseThrow();
                        var local = c.create(Component.class);
                        if (!CompiledPlans.find(Component.class).orElseThrow().supports(CompiledServicePlan.Phase.INJECT))
                            throw new AssertionError("generated injection not available");
                        log.accept(c.require(String.class,"component"));
                        c.own("resource",() -> log.accept("close:%s"));
                        %s
                    }
                    public void stop(ExtensionContext c) { log.accept("stop:%s"); }
                }
                @ServiceComponent final class Component {
                    @Implement(identifier="prefix") String prefix;
                    @Register(identifier="component") String message() { return prefix + "%s"; }
                }
                """
                .formatted(version, label, fail, label, label)
        );
        var cp = System.getProperty("java.class.path");
        int code = ToolProvider.getSystemJavaCompiler()
            .run(
                null,
                null,
                null,
                "--release",
                "25",
                "-proc:full",
                "-classpath",
                cp,
                "-processorpath",
                cp,
                "-encoding",
                "UTF-8",
                "-d",
                dir.toString(),
                source.toString()
            );
        check(code == 0, "Annotation processing failed: " + code);
        check(
            Files.isRegularFile(dir.resolve("META-INF/meteor/extensions.properties")),
            "Missing generated index"
        );
        check(
            Files.isRegularFile(dir.resolve("sample/Component__MeteorServicePlan.class")),
            "Missing generated container plan"
        );
        var archive = root.resolve("incoming.jar");
        // Reuse same input name. The runtime never holds an open handle to this file.
        try (var out = new JarOutputStream(Files.newOutputStream(archive));
            var paths = Files.walk(dir)) {
            for (var file : paths.filter(Files::isRegularFile).sorted().toList()) {
                out.putNextEntry(
                    new JarEntry(
                        dir.relativize(file).toString().replace(File.separatorChar, '/')
                    )
                );
                out.write(Files.readAllBytes(file));
                out.closeEntry();
            }
        }
        return archive;
    }
}
