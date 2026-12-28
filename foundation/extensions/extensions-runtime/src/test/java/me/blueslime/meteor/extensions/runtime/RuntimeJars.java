package me.blueslime.meteor.extensions.runtime;

import me.blueslime.meteor.core.api.*;
import me.blueslime.meteor.core.lifecycle.LifecycleContext;
import me.blueslime.meteor.core.concurrency.TaskBody;
import me.blueslime.meteor.core.events.Event;
import me.blueslime.meteor.core.time.RepeatMode;
import me.blueslime.meteor.extensions.api.*;
import javax.tools.ToolProvider;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.jar.*;

final class RuntimeJars {
    static ExtensionDescriptor descriptor(
        String id,
        String version,
        String entry,
        List<ExtensionDependency> deps,
        ReloadPolicy policy,
        String... exports
    ) {
        return new ExtensionDescriptor(
            MeteorIdentity.of(id, version),
            entry,
            VersionRange.any(),
            0,
            Set.of(),
            Set.of(exports),
            deps,
            List.of(),
            List.of(),
            "",
            "",
            policy
        );
    }

    static ExtensionDescriptor spec(
        String id,
        String version,
        String entry,
        ExtensionDependency... deps
    ) {
        return descriptor(id, version, entry, List.of(deps), ReloadPolicy.HOT_RELOAD);
    }

    static ExtensionDependency dep(String id, String range, boolean optional, String... packages) {
        return new ExtensionDependency(
            NamespacedKey.parse(id),
            VersionRange.parse(range),
            optional,
            Set.of(packages)
        );
    }

    static Path compile(Path root, Map<String, String> sources, Path... extra) throws Exception {
        var dir = Files.createTempDirectory(root, "source-");
        var classes = Files.createDirectories(dir.resolve("classes"));
        var cp = new LinkedHashSet<String>();
        for (var type : List.of(
            Extension.class,
            me.blueslime.meteor.container.api.ServiceResolver.class,
            NamespacedKey.class,
            LifecycleContext.class,
            TaskBody.class,
            Event.class,
            RepeatMode.class,
            RuntimeProbe.class
        )) {
            cp.add(
                Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI())
                    .toString()
            );
        }
        for (var path : extra) {
            cp.add(path.toString());
        }
        var args = new ArrayList<>(
            List.of(
                "--release",
                "25",
                "-proc:none",
                "-encoding",
                "UTF-8",
                "-classpath",
                String.join(File.pathSeparator, cp),
                "-d",
                classes.toString()
            )
        );
        for (var entry : sources.entrySet()) {
            var path = dir.resolve(entry.getKey().replace('.', '/') + ".java");
            Files.createDirectories(path.getParent());
            Files.writeString(path, entry.getValue());
            args.add(path.toString());
        }
        var messages = new ByteArrayOutputStream();
        int code = ToolProvider.getSystemJavaCompiler()
            .run(null, messages, messages, args.toArray(String[]::new));
        if (code != 0) {
            throw new AssertionError(messages.toString());
        }
        return classes;
    }

    static Path jar(
        Path root,
        String filename,
        List<ExtensionDescriptor> specs,
        Map<String, String> sources,
        Path... cp
    )
        throws Exception {
        var classes = compile(root, sources, cp);
        var archive = root.resolve(filename);
        try (var out = new JarOutputStream(Files.newOutputStream(archive));
            var walk = Files.walk(classes)) {
            for (var path : walk.filter(Files::isRegularFile).sorted().toList()) {
                out.putNextEntry(
                    new JarEntry(
                        classes.relativize(path)
                            .toString()
                            .replace(File.separatorChar, '/')
                    )
                );
                out.write(Files.readAllBytes(path));
                out.closeEntry();
            }
            out.putNextEntry(new JarEntry(ExtensionDescriptorCodec.RESOURCE));
            out.write(ExtensionDescriptorCodec.encode(specs));
            out.closeEntry();
        }
        return archive;
    }

    static String source(String name, String start, String active, String stop) {
        int dot = name.lastIndexOf('.');
        return """
            package %s;
            import me.blueslime.meteor.extensions.api.*;
            import me.blueslime.meteor.extensions.runtime.RuntimeProbe;
            import me.blueslime.meteor.core.time.RepeatMode;
            import java.time.Duration;
            public class %s implements Extension {
                RuntimeProbe p;
                public %s() { check(); }
                void check() {
                    if (getClass().getClassLoader() != Thread.currentThread().getContextClassLoader())
                        throw new IllegalStateException("wrong TCCL");
                }
                public void start(ExtensionContext c) throws Exception {
                    check();
                    p = c.find(RuntimeProbe.class).orElseThrow();
                    %s
                }
                public void activated(ExtensionSession s) throws Exception {
                    check();
                    %s
                }
                public void stop(ExtensionContext c) throws Exception {
                    check();
                    %s
                }
            }
            """
            .formatted(
                name.substring(0, dot),
                name.substring(dot + 1),
                name.substring(dot + 1),
                start,
                active,
                stop
            );
    }

    static Path single(
        Path root,
        String filename,
        ExtensionDescriptor spec,
        String start,
        String active,
        String stop
    )
        throws Exception {
        return jar(
            root,
            filename,
            List.of(spec),
            Map.of(spec.entrypoint(), source(spec.entrypoint(), start, active, stop))
        );
    }
}
