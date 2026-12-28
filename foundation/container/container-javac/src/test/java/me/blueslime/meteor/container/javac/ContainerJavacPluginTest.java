package me.blueslime.meteor.container.javac;

import me.blueslime.meteor.container.api.*;
import me.blueslime.meteor.container.runtime.*;
import me.blueslime.meteor.container.processor.ContainerProcessor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.File;
import java.net.URLClassLoader;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;

class ContainerJavacPluginTest {
    @TempDir
    Path root;

    private record Result(
        Path classes,
        String diagnostics
    ) {}

    private static final List<String> EXPORTS = List.of("api", "code", "parser", "tree", "util");

    private static String source(String body) {
        return """
            package fixture;
            import me.blueslime.meteor.container.api.ServiceComponent;
            import me.blueslime.meteor.implementation.data.Implement;
            import me.blueslime.meteor.implementation.data.Register;
            """
            + body;
    }

    private Result compile(Map<String, String> sources, boolean plugin, boolean apt)
        throws Exception {
        Path dir = Files.createTempDirectory(root, "javac-"),
            classes = Files.createDirectories(dir.resolve("classes"));
        Path output = dir.resolve("compiler.log");
        // Use actual compiler binary and explicit processor/plugin path. Surefire itself
        // neither exports javac internals nor loads compiler classes at runtime.
        var cp = new LinkedHashSet<String>();
        for (var type : List.of(
            ContainerJavacPlugin.class,
            CompiledServicePlan.class,
            ServiceContainer.class,
            ContainerProcessor.class
        )) {
            cp.add(
                Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI())
                    .toString()
            );
        }
        var args = new ArrayList<String>();
        args.add(Path.of(System.getProperty("java.home"), "bin", "javac").toString());
        if (plugin) {
            for (String pkg : EXPORTS) {
                args.add(
                    "-J--add-exports=jdk.compiler/com.sun.tools.javac." + pkg + "=ALL-UNNAMED"
                );
            }
        }
        args.addAll(
            List.of(
                "--release",
                "25",
                "-encoding",
                "UTF-8",
                "-classpath",
                String.join(File.pathSeparator, cp),
                "-processorpath",
                String.join(File.pathSeparator, cp),
                "-d",
                classes.toString()
            )
        );
        if (plugin) {
            args.add("-Xplugin:MeteorContainer");
        }
        if (apt) {
            args.addAll(List.of("-proc:full", "-processor", ContainerProcessor.class.getName()));
        } else {
            args.add("-proc:none");
        }
        for (var entry : sources.entrySet()) {
            var file = dir.resolve(entry.getKey().replace('.', '/') + ".java");
            Files.createDirectories(file.getParent());
            Files.writeString(file, entry.getValue());
            args.add(file.toString());
        }
        var process = new ProcessBuilder(args)
            .redirectErrorStream(true)
            .redirectOutput(output.toFile())
            .start();
        if (!process.waitFor(30, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            fail("javac timeout");
        }
        String diagnostics = Files.readString(output);
        assertEquals(0, process.exitValue(), diagnostics);
        return new Result(classes, diagnostics);
    }

    private URLClassLoader loader(Result result) throws Exception {
        return new URLClassLoader(
            new java.net.URL[] { result.classes().toUri().toURL() },
            getClass().getClassLoader()
        );
    }

    private static String direct(String marker) {
        return source(
            """
                @ServiceComponent public class Main {
                    private final String prefix;
                    @Implement(identifier="count") private int count;
                    @Register(identifier="local") private String local;
                    public int calls;
                    @Implement private Main(@Implement(identifier="input") String prefix){this.prefix=prefix;}
                    @Implement private void init(@Implement(identifier="suffix") String suffix){local=prefix+suffix+"%s";calls++;}
                    @Register(identifier="number") private int size(){return count+1;}
                }
                """
                .formatted(marker)
        );
    }

    private static void register(ServiceContainer container) {
        container.register(String.class, "input", "hello");
        container.register(String.class, "suffix", "-value");
        container.register(int.class, "count", 7);
    }

    @Test
    void realJavacNestmateInvokesPrivateMembersAndWinsOverApt() throws Exception {
        var result = compile(Map.of("fixture.Main", direct("-direct")), true, true);
        assertTrue(
            Files.exists(result.classes().resolve("fixture/Main$__MeteorServicePlan.class")),
            result.diagnostics()
        );
        assertTrue(Files.exists(result.classes().resolve("fixture/Main__MeteorServicePlan.class")));
        try (var loader = loader(result);
            var container = new ServiceContainer()) {
            var type = loader.loadClass("fixture.Main");
            var plan = CompiledPlans.find(type).orElseThrow();
            assertSame(type, plan.type());
            assertSame(type, plan.getClass().getDeclaringClass());
            assertTrue(Arrays.stream(CompiledServicePlan.Phase.values()).allMatch(plan::supports));
            assertSame(plan, CompiledPlans.find(type).orElseThrow());
            register(container);
            var object = container.create(type);
            assertEquals(1, type.getField("calls").get(object));
            assertEquals("hello-value-direct", container.require(String.class, "local"));
            assertEquals(8, container.require(int.class, "number"));
            // Classfile inspection proves emitted access is ordinary nestmate bytecode, not
            // reflection.
            Path javap = Path.of(System.getProperty("java.home"), "bin", "javap");
            var p = new ProcessBuilder(
                javap.toString(),
                "-c",
                "-p",
                "-classpath",
                result.classes().toString(),
                "fixture.Main$__MeteorServicePlan"
            )
                .redirectErrorStream(true)
                .start();
            String bytecode = new String(
                p.getInputStream().readAllBytes(),
                java.nio.charset.StandardCharsets.UTF_8
            );
            assertTrue(p.waitFor(10, TimeUnit.SECONDS));
            assertEquals(0, p.exitValue(), bytecode);
            assertTrue(bytecode.contains("fixture/Main.\"<init>\""), bytecode);
            assertTrue(bytecode.contains("fixture/Main.init"), bytecode);
            assertTrue(bytecode.contains("fixture/Main.count"), bytecode);
            assertFalse(bytecode.contains("java/lang/reflect"), bytecode);
        }
    }

    @Test
    void independentClassloadersAndNoPluginRuntimeFallback() throws Exception {
        var a = compile(Map.of("fixture.Main", direct("-a")), true, false);
        var b = compile(Map.of("fixture.Main", direct("-b")), true, false);
        var ordinary = compile(Map.of("fixture.Main", direct("-reflection")), false, false);
        try (var first = loader(a);
            var second = loader(b);
            var third = loader(ordinary);
            var c1 = new ServiceContainer();
            var c2 = new ServiceContainer();
            var c3 = new ServiceContainer()) {
            var x = first.loadClass("fixture.Main");
            var y = second.loadClass("fixture.Main");
            var z = third.loadClass("fixture.Main");
            assertNotSame(x, y);
            var px = CompiledPlans.find(x).orElseThrow();
            var py = CompiledPlans.find(y).orElseThrow();
            assertSame(x, px.type());
            assertSame(y, py.type());
            assertNotSame(px.getClass(), py.getClass());
            assertTrue(CompiledPlans.find(z).isEmpty());
            register(c1);
            register(c2);
            register(c3);
            c1.create(x);
            c2.create(y);
            c3.create(z);
            assertEquals("hello-value-a", c1.require(String.class, "local"));
            assertEquals("hello-value-b", c2.require(String.class, "local"));
            assertEquals("hello-value-reflection", c3.require(String.class, "local"));
        }
    }

    @Test
    void inheritanceGenericsOverloadsAndUnmarkedDeclineToExistingPlan() throws Exception {
        var result = compile(
            Map.of(
                "fixture.Base",
                source(
                    "public class Base {@Implement(identifier=\"input\") private String input; protected String input(){return input;}}"
                ),
                "fixture.Child",
                source(
                    "@ServiceComponent public class Child extends Base {private Child(){} @Register(identifier=\"out\") private String out(){return input();}}"
                ),
                "fixture.Generic",
                source(
                    "@ServiceComponent public class Generic<T>{private Generic(){}}"
                ),
                "fixture.Overloaded",
                source(
                    "@ServiceComponent public class Overloaded{private Overloaded(){} private Overloaded(String s){}}"
                ),
                "fixture.Plain",
                source("public class Plain {private Plain(){}}")
            ),
            true,
            true
        );
        for (String name : List.of("Child", "Generic", "Overloaded", "Plain")) {
            assertFalse(
                Files.exists(
                    result.classes()
                        .resolve("fixture/" + name + "$__MeteorServicePlan.class")
                ),
                result.diagnostics()
            );
        }
        try (var loader = loader(result);
            var container = new ServiceContainer()) {
            container.register(String.class, "input", "inherited");
            var child = loader.loadClass("fixture.Child");
            var plan = CompiledPlans.find(child).orElseThrow();
            assertNull(plan.getClass().getDeclaringClass());
            container.create(child);
            assertEquals("inherited", container.require(String.class, "out"));
            for (String name : List.of("Generic", "Overloaded", "Plain")) {
                assertNotNull(container.create(loader.loadClass("fixture." + name)));
            }
        }
    }

    @Test
    void invalidMembersNotSilentlyAcceptedAndNullProviderRejected() throws Exception {
        var result = compile(
            Map.of(
                "fixture.Bad",
                source(
                    "@ServiceComponent public class Bad{@Implement static int invalid;}"
                ),
                "fixture.NullExport",
                source(
                    "@ServiceComponent public class NullExport{private NullExport(){} @Register private String invalid(){return null;}}"
                )
            ),
            true,
            false
        );
        assertFalse(
            Files.exists(result.classes().resolve("fixture/Bad$__MeteorServicePlan.class"))
        );
        try (var loader = loader(result);
            var container = new ServiceContainer()) {
            assertThrows(
                ServiceResolutionException.class,
                () -> container.create(loader.loadClass("fixture.Bad"))
            );
            var type = loader.loadClass("fixture.NullExport");
            assertTrue(
                CompiledPlans.find(type)
                    .orElseThrow()
                    .supports(CompiledServicePlan.Phase.EXPORT)
            );
            assertThrows(ServiceResolutionException.class, () -> container.create(type));
        }
    }

    @Test
    void sameIdentifierDifferentContractsAndAttributedDuplicateValidation() throws Exception {
        var result = compile(
            Map.of(
                "fixture.Multi",
                source(
                    """
                        @ServiceComponent public class Multi {
                            @Register private final String text="ok";
                            @Register private final int number=5;
                        }
                        """
                ),
                "fixture.Duplicate",
                source(
                    """
                        @ServiceComponent public class Duplicate {
                            @Register private String alpha="a";
                            @Register private java.lang.String beta="b";
                            @Implement private void sideEffect(){throw new AssertionError("must validate first");}
                        }
                        """
                )
            ),
            true,
            false
        );
        try (var loader = loader(result);
            var container = new ServiceContainer()) {
            var multi = loader.loadClass("fixture.Multi");
            assertTrue(CompiledPlans.find(multi).isPresent());
            container.create(multi);
            assertEquals("ok", container.require(String.class));
            assertEquals(5, container.require(int.class));
            var duplicate = loader.loadClass("fixture.Duplicate");
            assertTrue(CompiledPlans.find(duplicate).isPresent());
            assertThrows(ServiceResolutionException.class, () -> container.create(duplicate));
        }
    }
}
