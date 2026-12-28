package me.blueslime.meteor.extensions.loader;

import me.blueslime.meteor.core.api.*;
import me.blueslime.meteor.core.lifecycle.LifecycleContext;
import me.blueslime.meteor.extensions.api.*;
import javax.tools.ToolProvider;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.jar.*;

final class JarFixtures {
    private JarFixtures() {}

    static Path compile(Path root, Map<String, String> sources, Path... extra) throws Exception {
        var dir = Files.createTempDirectory(root, "compile-");
        var classes = Files.createDirectories(dir.resolve("classes"));
        var cp = new LinkedHashSet<String>();
        for (var type : List.of(
            Extension.class,
            me.blueslime.meteor.container.api.ServiceResolver.class,
            NamespacedKey.class,
            LifecycleContext.class,
            me.blueslime.meteor.modules.api.api.PlatformModule.class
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

    static Map<String, byte[]> classes(Path dir) throws IOException {
        var result = new TreeMap<String, byte[]>();
        try (var walk = Files.walk(dir)) {
            for (var path : walk.filter(Files::isRegularFile).toList()) {
                result.put(
                    dir.relativize(path).toString().replace(File.separatorChar, '/'),
                    Files.readAllBytes(path)
                );
            }
        }
        return result;
    }

    static Path write(Path jar, Map<String, byte[]> entries, Manifest manifest) throws IOException {
        try (var out = manifest == null
            ? new JarOutputStream(Files.newOutputStream(jar))
            : new JarOutputStream(Files.newOutputStream(jar), manifest)) {
            for (var entry : entries.entrySet()) {
                var item = new JarEntry(entry.getKey());
                item.setTime(0);
                out.putNextEntry(item);
                out.write(entry.getValue());
                out.closeEntry();
            }
        }
        return jar;
    }

    static ExtensionDescriptor spec(
        String version,
        String name,
        List<HostDependency> hosts,
        List<ExtensionDependency> deps
    ) {
        return new ExtensionDescriptor(
            MeteorIdentity.of("demo:main", version),
            name,
            VersionRange.any(),
            0,
            Set.of(),
            Set.of("fixture.api"),
            deps,
            hosts,
            List.of(),
            "",
            "",
            ReloadPolicy.HOT_RELOAD
        );
    }

    static Map<String, byte[]> modernEntries(
        Path root,
        String value,
        ExtensionDescriptor spec,
        String extra,
        Path... cp
    )
        throws Exception {
        String source = """
            package fixture;
            import me.blueslime.meteor.extensions.api.*;
            public class Main implements Extension {
                static { System.setProperty("meteor.fixture.init", "%s"); }
                public Main() {
                    if (Thread.currentThread().getContextClassLoader() != getClass().getClassLoader())
                        throw new IllegalStateException("Wrong TCCL");
                }
                public void start(ExtensionContext context) {}
                public String value() { return Helper.value(); }
                %s
            }
            class Helper { static String value() { return "%s"; } }
            """
            .formatted(value, extra, value);
        var entries = classes(compile(root, Map.of("fixture.Main", source), cp));
        entries.put(
            ExtensionDescriptorCodec.RESOURCE,
            ExtensionDescriptorCodec.encode(List.of(spec))
        );
        entries.put("fixture/message.txt", value.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        return entries;
    }

    static Path modern(Path root, String filename, String version, String value) throws Exception {
        var spec = spec(version, "fixture.Main", List.of(), List.of());
        return write(root.resolve(filename), modernEntries(root, value, spec, ""), null);
    }
}
