import me.blueslime.meteor.core.api.*;
import me.blueslime.meteor.core.lifecycle.*;
import me.blueslime.meteor.extensions.api.*;
import me.blueslime.meteor.extensions.loader.*;

import javax.tools.ToolProvider;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.jar.*;

/** Real JARs and explicit manual lifecycle orchestration. Not extensions-runtime. */
public final class ExtensionLoaderExample {
    static final NamespacedKey ID = NamespacedKey.parse("demo:status");
    static final MeteorIdentity HOST = MeteorIdentity.of("demo:meteor", "4.0.0-SNAPSHOT");
    static final LoadEnvironment ENVIRONMENT = LoadEnvironment.standalone(HOST.version());

    record Context(
        ActivationId activation,
        ExtensionDescriptor descriptor,
        Path dataDirectory,
        LifecycleContext lifecycle
    )
        implements ExtensionContext {
        public <T> Optional<T> find(Class<T> type) {
            return Optional.empty();
        }
    }

    static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    static Path build(Path temp, Path jar, String version, boolean fail) throws Exception {
        Path work = Files.createTempDirectory(temp, "compile-");
        Path source = work.resolve("demo/Status.java");
        Files.createDirectories(source.getParent());
        Path output = Files.createDirectories(work.resolve("classes"));
        String code = """
            package demo;
            import me.blueslime.meteor.extensions.api.*;
            public class Status implements Extension {
                public void start(ExtensionContext context) throws Exception {
                    if (Thread.currentThread().getContextClassLoader() != getClass().getClassLoader())
                        throw new AssertionError("Wrong activation TCCL");
                    System.setProperty("meteor.example.version", "%s");
                    context.own("resource", () -> System.setProperty("meteor.example.cleanup", "%s"));
                    if (%s) throw new java.io.IOException("Simulated startup failure");
                }
                public void stop(ExtensionContext context) {
                    System.setProperty("meteor.example.stop", "%s");
                }
            }
            """
            .formatted(version, version, fail, version);
        Files.writeString(source, code);
        var cp = String.join(
            File.pathSeparator,
            List.of(
                Extension.class,
                me.blueslime.meteor.container.api.ServiceResolver.class,
                NamespacedKey.class,
                LifecycleContext.class
            )
                .stream()
                .map(
                    c -> {
                        try {
                            return Path.of(
                                c.getProtectionDomain()
                                    .getCodeSource()
                                    .getLocation()
                                    .toURI()
                            )
                                .toString();
                        } catch (Exception ex) {
                            throw new IllegalStateException(ex);
                        }
                    }
                )
                .toList()
        );
        check(
            ToolProvider.getSystemJavaCompiler()
                .run(
                    null,
                    System.out,
                    System.err,
                    "--release",
                    "25",
                    "-proc:none",
                    "-classpath",
                    cp,
                    "-d",
                    output.toString(),
                    source.toString()
                ) == 0,
            "JAR fixture compile failed"
        );
        var descriptor = new ExtensionDescriptor(
            MeteorIdentity.of(ID, MeteorVersion.parse(version)),
            "demo.Status",
            VersionRange.parse("[4.0.0-SNAPSHOT,5.0.0)"),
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
        try (var stream = new JarOutputStream(Files.newOutputStream(jar))) {
            stream.putNextEntry(new JarEntry("demo/Status.class"));
            stream.write(Files.readAllBytes(output.resolve("demo/Status.class")));
            stream.closeEntry();
            stream.putNextEntry(new JarEntry(ExtensionDescriptorCodec.RESOURCE));
            stream.write(ExtensionDescriptorCodec.encode(List.of(descriptor)));
            stream.closeEntry();
        }
        return jar;
    }

    static Class<?> runGeneration(
        JarExtensionLoader engine,
        StagedJar artifact,
        Path data,
        boolean fail
    )
        throws Exception {
        try (var generation = engine.open(artifact, ENVIRONMENT);
            var lease = generation.acquire(ID)) {
            var type = lease.type();
            var instance = lease.instantiate();
            var activation = ActivationId.create(ID);
            var descriptor = artifact.inspection().extensions().getFirst();
            String version = descriptor.identity().version().toString();
            var callerLoader = Thread.currentThread().getContextClassLoader();
            try (var lifecycle = LifecycleCoordinator.builder(HOST)
                .add(
                    ID,
                    new Lifecycle() {
                        @Override
                        public void start(LifecycleContext c) throws Exception {
                            lease.withContext(
                                () -> {
                                    instance.start(
                                        new Context(
                                            activation,
                                            descriptor,
                                            data,
                                            c
                                        )
                                    );
                                    return null;
                                }
                            );
                        }

                        @Override
                        public void stop(LifecycleContext c) throws Exception {
                            lease.withContext(
                                () -> {
                                    instance.stop(
                                        new Context(
                                            activation,
                                            descriptor,
                                            data,
                                            c
                                        )
                                    );
                                    return null;
                                }
                            );
                        }
                    }
                )
                .build()) {
                if (fail) {
                    try {
                        lifecycle.start();
                        throw new AssertionError("Expected startup failure");
                    } catch (LifecycleException ex) {
                        check(ex.getCause() instanceof IOException, "Original startup cause lost");
                        check(ex.failures().size() == 1, "Unexpected rollback errors");
                    }
                } else {
                    lifecycle.start();
                    lifecycle.stop();
                }
                check(
                    version.equals(System.getProperty("meteor.example.version")),
                    "Wrong JAR ran"
                );
                check(
                    version.equals(System.getProperty("meteor.example.stop")),
                    "Stop not invoked"
                );
                check(
                    version.equals(System.getProperty("meteor.example.cleanup")),
                    "Resource not retired"
                );
                check(Thread.currentThread().getContextClassLoader() == callerLoader, "TCCL leak");
            }
            return type; // retained only for identity comparison in this fixture, not runtime code
        }
    }

    public static void main(String[] args) throws Exception {
        var temp = Files.createTempDirectory("meteor-extension-example-");
        try {
            var engine = new JarExtensionLoader(temp.resolve("staging"), LoaderLimits.defaults());
            var incoming = build(temp, temp.resolve("module.jar"), "1.0.0", false);
            var data = Files.createDirectories(temp.resolve("data"));
            try (var knownGood = engine.stage(incoming)) {
                var first = runGeneration(engine, knownGood, data, false);
                build(temp, incoming, "2.0.0", true);
                try (var failed = engine.stage(incoming)) {
                    var rejected = runGeneration(engine, failed, data, true);
                    check(first != rejected, "Old classloader reused");
                }
                var restored = runGeneration(engine, knownGood, data, false);
                check(first != restored, "Rollback did not open a fresh loader");
                build(temp, incoming, "2.1.0", false);
                try (var update = engine.stage(incoming)) {
                    check(
                        restored != runGeneration(engine, update, data, false),
                        "Update reused loader"
                    );
                }
            }
            try (var files = Files.list(temp.resolve("staging"))) {
                check(files.findAny().isEmpty(), "Staged files leaked");
            }
            System.out.println(
                "Extension loader: real JAR v1, failed v2 lifecycle rollback, fresh known-good v1, v2.1: OK"
            );
        } finally {
            System.clearProperty("meteor.example.version");
            System.clearProperty("meteor.example.stop");
            System.clearProperty("meteor.example.cleanup");
            try (var paths = Files.walk(temp)) {
                for (var path : paths.sorted(Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(path);
                }
            }
        }
    }
}
