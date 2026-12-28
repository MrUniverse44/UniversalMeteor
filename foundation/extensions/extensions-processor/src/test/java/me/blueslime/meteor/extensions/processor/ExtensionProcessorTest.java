package me.blueslime.meteor.extensions.processor;

import me.blueslime.meteor.core.api.*;
import me.blueslime.meteor.core.concurrency.TaskBody;
import me.blueslime.meteor.core.events.Event;
import me.blueslime.meteor.core.lifecycle.LifecycleContext;
import me.blueslime.meteor.core.time.RepeatMode;
import me.blueslime.meteor.extensions.api.*;
import me.blueslime.meteor.extensions.loader.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.annotation.processing.*;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.TypeElement;
import javax.tools.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.jar.*;

import static org.junit.jupiter.api.Assertions.*;

class ExtensionProcessorTest {
    @TempDir
    Path root;

    record Compile(
        boolean success,
        String output,
        Path classes
    ) {
        Path index() {
            return classes.resolve(ExtensionDescriptorCodec.RESOURCE);
        }
    }

    private Compile compile(Map<String, String> sources) throws Exception {
        return compile(sources, null, null);
    }

    private Compile compile(
        Map<String, String> sources,
        byte[] previous,
        List<Processor> processors
    )
        throws Exception {
        var dir = Files.createTempDirectory(root, "compile-");
        var classes = Files.createDirectories(dir.resolve("classes"));
        if (previous != null) {
            var index = classes.resolve(ExtensionDescriptorCodec.RESOURCE);
            Files.createDirectories(index.getParent());
            Files.write(index, previous);
        }
        var cp = new LinkedHashSet<String>();
        for (var type : List.of(
            ExtensionProcessor.class,
            Extension.class,
            me.blueslime.meteor.container.api.ServiceResolver.class,
            NamespacedKey.class,
            LifecycleContext.class,
            TaskBody.class,
            Event.class,
            RepeatMode.class
        )) {
            cp.add(
                Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI())
                    .toString()
            );
        }
        var paths = new ArrayList<Path>();
        for (var entry : sources.entrySet()) {
            var path = dir.resolve(entry.getKey().replace('.', '/') + ".java");
            Files.createDirectories(path.getParent());
            Files.writeString(path, entry.getValue());
            paths.add(path);
        }
        var args = List.of(
            "--release",
            "25",
            "-proc:full",
            "-encoding",
            "UTF-8",
            "-classpath",
            String.join(File.pathSeparator, cp),
            "-processorpath",
            String.join(File.pathSeparator, cp),
            "-d",
            classes.toString()
        );
        var compiler = ToolProvider.getSystemJavaCompiler();
        var diagnostics = new DiagnosticCollector<JavaFileObject>();
        var messages = new StringWriter();
        boolean ok;
        try (var manager = compiler.getStandardFileManager(diagnostics, null, null)) {
            var task = compiler.getTask(
                messages,
                manager,
                diagnostics,
                args,
                null,
                manager.getJavaFileObjectsFromPaths(paths)
            );
            if (processors != null) {
                task.setProcessors(processors);
            }
            ok = task.call();
        }
        return new Compile(ok, messages + " " + diagnostics.getDiagnostics(), classes);
    }

    private String source(String name, String arguments, String extra) {
        return """
            package fixtures;
            import me.blueslime.meteor.extensions.api.*;
            import me.blueslime.meteor.extensions.api.annotation.*;
            @MeteorExtension(%s)
            public class %s implements Extension {
                public void start(ExtensionContext c) {}
                %s
            }
            """
            .formatted(arguments, name, extra);
    }

    private void invalid(Map<String, String> sources, String contains) throws Exception {
        var result = compile(sources);
        assertFalse(result.success, result.output);
        assertTrue(result.output.contains(contains), result.output);
        assertFalse(Files.exists(result.index()));
    }

    @Test
    void serviceDiscoveredProcessorGeneratesIndexAcceptedByActualLoader() throws Exception {
        var result = compile(
            Map.of(
                "fixtures.Main",
                source(
                    "Main",
                    """
                        id="demo:main", version="2.3.4", name="Meteor Demo", meteorVersions="[4.0.0,5.0.0)",
                        platforms={"standalone"}, authors={"Justin"}, description="Unicode: extensión",
                        dataDirectory="demo", exports={"fixtures.api"}, priority=7, reload=ReloadPolicy.HOT_RELOAD,
                        hosts={@RequiresHost(name="OptionalHost", optional=true, imports={"host.api"})},
                        dependencies={@RequiresExtension(id="demo:absent", optional=true, versions="*")}
                        """,
                    ""
                )
            )
        );
        assertTrue(result.success, result.output);
        var descriptor = ExtensionDescriptorCodec.decode(Files.readAllBytes(result.index()), 16).getFirst();
        assertEquals("demo:main", descriptor.id().toString());
        assertEquals("2.3.4", descriptor.identity().version().toString());
        assertEquals("Meteor Demo", descriptor.identity().displayName());
        assertEquals("Unicode: extensión", descriptor.description());
        assertEquals(List.of("Justin"), descriptor.authors());
        assertEquals(7, descriptor.priority());
        assertEquals(ReloadPolicy.HOT_RELOAD, descriptor.reloadPolicy());
        assertTrue(descriptor.hostDependencies().getFirst().optional());
        assertTrue(descriptor.dependencies().getFirst().optional());
        var jar = root.resolve("generated.jar");
        try (var out = new JarOutputStream(Files.newOutputStream(jar));
            var paths = Files.walk(result.classes)) {
            for (var file : paths.filter(Files::isRegularFile).sorted().toList()) {
                out.putNextEntry(
                    new JarEntry(
                        result.classes
                            .relativize(file)
                            .toString()
                            .replace(File.separatorChar, '/')
                    )
                );
                out.write(Files.readAllBytes(file));
                out.closeEntry();
            }
        }
        var loader = new JarExtensionLoader(root.resolve("stage"), LoaderLimits.defaults());
        try (var staged = loader.stage(jar);
            var loaded = loader.open(
                staged,
                LoadEnvironment.standalone(MeteorVersion.parse("4.0.0"))
            );
            var lease = loaded.acquire(descriptor.id())) {
            assertEquals(descriptor, loaded.inspection().extensions().getFirst());
            assertInstanceOf(Extension.class, lease.instantiate());
            assertEquals(0, lease.type().getDeclaredAnnotations().length);
        }
    }

    @Test
    void sortedDeterministicIndexAcrossSourceOrderAndNestedBinaryNames() throws Exception {
        var a = source("Alpha", "id=\"demo:z\", version=\"1.0.0\"", "");
        var b = """
            package fixtures;
            import me.blueslime.meteor.extensions.api.*;
            import me.blueslime.meteor.extensions.api.annotation.*;
            public class Outer {
              @MeteorExtension(id="demo:a",version="1.0.0")
              public static class Inner implements Extension {
                public void start(ExtensionContext c) {}
              }
            }
            """;
        var x = new LinkedHashMap<String, String>();
        x.put("fixtures.Alpha", a);
        x.put("fixtures.Outer", b);
        var y = new LinkedHashMap<String, String>();
        y.put("fixtures.Outer", b);
        y.put("fixtures.Alpha", a);
        var first = compile(x);
        var second = compile(y);
        assertTrue(first.success, first.output);
        assertTrue(second.success, second.output);
        assertArrayEquals(Files.readAllBytes(first.index()), Files.readAllBytes(second.index()));
        var entries = ExtensionDescriptorCodec.decode(Files.readAllBytes(first.index()), 8);
        assertEquals("fixtures.Outer$Inner", entries.getFirst().entrypoint());
        assertEquals(ReloadPolicy.RESTART_REQUIRED, entries.getFirst().reloadPolicy());
        assertEquals("fixtures.Alpha", entries.getLast().entrypoint());
    }

    @Test
    void rejectsWrongEntrypointTypesAndConstructors() throws Exception {
        invalid(
            Map.of(
                "fixtures.Main",
                source("Main", "id=\"demo:a\",version=\"1.0.0\"", "private Main() {}")
            ),
            "public no-argument constructor"
        );
        invalid(
            Map.of(
                "fixtures.Main",
                source("Main", "id=\"demo:a\",version=\"1.0.0\"", "public Main(int n) {}")
            ),
            "public no-argument constructor"
        );
        invalid(
            Map.of(
                "fixtures.Main",
                source("Main", "id=\"demo:a\",version=\"1.0.0\"", "")
                    .replace("public class", "public abstract class")
            ),
            "concrete class"
        );
        invalid(
            Map.of(
                "fixtures.Main",
                source("Main", "id=\"demo:a\",version=\"1.0.0\"", "")
                    .replace(" implements Extension", "")
            ),
            "must implement"
        );
        invalid(
            Map.of(
                "fixtures.Main",
                source("Main", "id=\"demo:a\",version=\"1.0.0\"", "")
                    .replace("public class", "class")
            ),
            "must be public"
        );
    }

    @Test
    void rejectsMalformedMetadataAndDuplicateIdentifiers() throws Exception {
        invalid(
            Map.of("fixtures.Main", source("Main", "id=\"demo:a\",version=\"broken\"", "")),
            "version"
        );
        invalid(
            Map.of(
                "fixtures.Main",
                source(
                    "Main",
                    "id=\"demo:a\",version=\"1.0.0\",dataDirectory=\"../escape\"",
                    ""
                )
            ),
            "data directory"
        );
        invalid(
            Map.of(
                "fixtures.Main",
                source(
                    "Main",
                    "id=\"demo:a\",version=\"1.0.0\",exports={\"same.pkg\",\"same.pkg\"}",
                    ""
                )
            ),
            "Duplicate exports"
        );
        invalid(
            Map.of(
                "fixtures.A",
                source("A", "id=\"demo:a\",version=\"1.0.0\"", ""),
                "fixtures.B",
                source("B", "id=\"demo:a\",version=\"1.0.0\"", "")
            ),
            "Duplicate extension id"
        );
    }

    @Test
    void rejectsLocalCycleVersionAndUnexportedImport() throws Exception {
        invalid(
            Map.of(
                "fixtures.A",
                source(
                    "A",
                    "id=\"demo:a\",version=\"1.0.0\",dependencies=@RequiresExtension(id=\"demo:b\")",
                    ""
                ),
                "fixtures.B",
                source(
                    "B",
                    "id=\"demo:b\",version=\"1.0.0\",dependencies=@RequiresExtension(id=\"demo:a\")",
                    ""
                )
            ),
            "Cyclic local"
        );
        invalid(
            Map.of(
                "fixtures.A",
                source(
                    "A",
                    "id=\"demo:a\",version=\"1.0.0\",dependencies=@RequiresExtension(id=\"demo:b\",versions=\"2.0.0\")",
                    ""
                ),
                "fixtures.B",
                source("B", "id=\"demo:b\",version=\"1.0.0\"", "")
            ),
            "Incompatible local extension version"
        );
        invalid(
            Map.of(
                "fixtures.A",
                source(
                    "A",
                    "id=\"demo:a\",version=\"1.0.0\",dependencies=@RequiresExtension(id=\"demo:b\",imports=\"fixture.api\")",
                    ""
                ),
                "fixtures.B",
                source("B", "id=\"demo:b\",version=\"1.0.0\"", "")
            ),
            "does not export"
        );
    }

    @Test
    void doesNotSilentlyReplaceConflictingIndex() throws Exception {
        var prior = "manual index".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        var result = compile(
            Map.of(
                "fixtures.Main",
                source("Main", "id=\"demo:a\",version=\"1.0.0\"", "")
            ),
            prior,
            null
        );
        assertFalse(result.success, result.output);
        assertTrue(result.output.contains("clean full build"), result.output);
        assertArrayEquals(prior, Files.readAllBytes(result.index()));
    }

    @Test
    void aggregatesGeneratedEntrypointsInLaterRounds() throws Exception {
        var later = new AbstractProcessor() {
            boolean generated;

            @Override
            public Set<String> getSupportedAnnotationTypes() {
                return Set.of("*");
            }

            @Override
            public SourceVersion getSupportedSourceVersion() {
                return SourceVersion.RELEASE_25;
            }

            @Override
            public boolean process(
                Set<? extends TypeElement> types,
                RoundEnvironment round
            ) {
                if (!generated && !round.processingOver()) {
                    generated = true;
                    try (var writer = processingEnv
                        .getFiler()
                        .createSourceFile("fixtures.Later")
                        .openWriter()) {
                        writer.write(
                            source("Later", "id=\"demo:later\",version=\"1.0.0\"", "")
                        );
                    } catch (IOException ex) {
                        throw new UncheckedIOException(ex);
                    }
                }
                return false;
            }
        };
        var result = compile(
            Map.of(
                "fixtures.Main",
                source("Main", "id=\"demo:main\",version=\"1.0.0\"", "")
            ),
            null,
            List.of(later, new ExtensionProcessor())
        );
        assertTrue(result.success, result.output);
        var entries = ExtensionDescriptorCodec.decode(Files.readAllBytes(result.index()), 8);
        assertEquals(
            List.of("demo:later", "demo:main"),
            entries.stream().map(d -> d.id().toString()).toList()
        );
    }

    @Test
    void doesNotGenerateIndexWithoutAnnotation() throws Exception {
        var result = compile(Map.of("fixtures.Plain", "package fixtures; public class Plain {}"));
        assertTrue(result.success, result.output);
        assertFalse(Files.exists(result.index()));
    }
}
