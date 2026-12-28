package me.blueslime.meteor.container.processor;

import me.blueslime.meteor.container.api.*;
import me.blueslime.meteor.container.runtime.*;
import me.blueslime.meteor.implementation.Implements;
import me.blueslime.meteor.implementation.data.EmptyImplementAction;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.*;
import java.io.*;
import java.net.URLClassLoader;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

class ContainerProcessorTest {
    @TempDir
    Path root;

    record Result(
        boolean ok,
        Path classes,
        Path generated,
        String diagnostics
    ) {}

    private Result compile(Map<String, String> sources, boolean process, String... extra)
        throws Exception {
        var dir = Files.createTempDirectory(root, "compiler-");
        var classes = Files.createDirectories(dir.resolve("classes"));
        var generated = Files.createDirectories(dir.resolve("generated"));
        var cp = new LinkedHashSet<String>();
        for (var type : List.of(
            ContainerProcessor.class,
            CompiledServicePlan.class,
            ServiceContainer.class
        )) {
            cp.add(
                Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI())
                    .toString()
            );
        }
        var args = new ArrayList<>(
            List.of(
                "--release",
                "25",
                "-encoding",
                "UTF-8",
                "-classpath",
                String.join(File.pathSeparator, cp),
                "-processorpath",
                String.join(File.pathSeparator, cp),
                process ? "-proc:full" : "-proc:none",
                "-d",
                classes.toString(),
                "-s",
                generated.toString()
            )
        );
        args.addAll(List.of(extra));
        for (var entry : sources.entrySet()) {
            var path = dir.resolve(entry.getKey().replace('.', '/') + ".java");
            Files.createDirectories(path.getParent());
            Files.writeString(path, entry.getValue());
            args.add(path.toString());
        }
        var messages = new ByteArrayOutputStream();
        int code = ToolProvider.getSystemJavaCompiler()
            .run(null, messages, messages, args.toArray(String[]::new));
        return new Result(
            code == 0,
            classes,
            generated,
            messages.toString(java.nio.charset.StandardCharsets.UTF_8)
        );
    }

    private URLClassLoader loader(Result result) throws Exception {
        assertTrue(result.ok, result.diagnostics);
        return new URLClassLoader(
            new java.net.URL[] { result.classes.toUri().toURL() },
            getClass().getClassLoader()
        );
    }

    private static String src(String body) {
        return "package fixture; import me.blueslime.meteor.container.api.*; import me.blueslime.meteor.implementation.data.*; "
            + body;
    }

    @Test
    void generatedConstructorFieldsMethodAndExportsUsedByRuntimeAndLegacy() throws Exception {
        var source = src(
            """
                public class Main {
                    final String value;
                    @Implement(identifier="count") int count;
                    @Register(identifier="local") String local;
                    public int injected;
                    @Implement public Main(@Implement(identifier="input") String value) { this.value=value; }
                    @Implement void set(@Implement(identifier="suffix") String suffix) { local=value+suffix; injected++; }
                    @Register(identifier="number") public int number() { return count+1; }
                }
                """
        );
        var result = compile(Map.of("fixture.Main", source), true);
        assertTrue(
            Files.isRegularFile(
                result.generated.resolve("fixture/Main__MeteorServicePlan.java")
            ),
            result.diagnostics
        );
        try (var loader = loader(result);
            var strict = new ServiceContainer()) {
            Class<?> type = loader.loadClass("fixture.Main");
            var plan = CompiledPlans.find(type).orElseThrow();
            assertTrue(plan.supports(CompiledServicePlan.Phase.CONSTRUCT));
            assertTrue(plan.supports(CompiledServicePlan.Phase.INJECT));
            assertTrue(plan.supports(CompiledServicePlan.Phase.EXPORT));
            strict.register(String.class, "input", "first");
            strict.register(String.class, "suffix", "-value");
            strict.register(int.class, "count", 7);
            var instance = strict.create(type);
            assertEquals(1, type.getField("injected").get(instance));
            assertEquals("first-value", strict.require(String.class, "local"));
            assertEquals(8, strict.require(int.class, "number"));
            assertFalse(strict.find(type).isPresent());
            var impl = new Implements();
            try {
                impl.update(String.class, "input", "legacy");
                impl.update(String.class, "suffix", "-value");
                impl.update(int.class, "count", 10);
                var old = impl.create(type);
                assertEquals(1, type.getField("injected").get(old));
                assertEquals(
                    "legacy-value",
                    impl.fetchClass(String.class, "local", EmptyImplementAction.NULL)
                );
                assertEquals(11, impl.fetchClass(int.class, "number", EmptyImplementAction.NULL));
                var fetched = impl.resolve(type, "component");
                assertSame(fetched, impl.resolve(type, "component"));
            } finally {
                impl.container().close();
            }
        }
    }

    @Test
    void privateAndInheritedMembersUseWholePhaseFallbackExactlyOnce() throws Exception {
        var base = src(
            """
                public class Base {
                    @Implement(identifier="name") private String name;
                    protected String value() {return name;}
                    @Implement protected void init() { throw new AssertionError("overridden"); }
                }
                """
        );
        var child = src(
            """
                public class Main extends Base {
                    public int calls;
                    private Main() {}
                    @Override @Implement protected void init() { calls++; }
                    @Register(identifier="out") private String output() { return value(); }
                }
                """
        );
        try (var loader = loader(compile(Map.of("fixture.Base", base, "fixture.Main", child), true));
            var c = new ServiceContainer()) {
            var type = loader.loadClass("fixture.Main");
            var plan = CompiledPlans.find(type).orElseThrow();
            assertFalse(plan.supports(CompiledServicePlan.Phase.CONSTRUCT));
            assertFalse(plan.supports(CompiledServicePlan.Phase.INJECT));
            assertFalse(plan.supports(CompiledServicePlan.Phase.EXPORT));
            c.register(String.class, "name", "inherited");
            var instance = c.create(type);
            assertEquals(1, type.getField("calls").get(instance));
            assertEquals("inherited", c.require(String.class, "out"));
        }
    }

    @Test
    void privateFieldFallbackDoesNotPreventGeneratedConstructorOrExport() throws Exception {
        var s = src(
            """
                @ServiceComponent public class Main {
                    final int n;
                    @Implement(identifier="v") private String value;
                    public Main() {n=1;}
                    @Register(identifier="out") String get() {return value+n;}
                }
                """
        );
        try (var loader = loader(compile(Map.of("fixture.Main", s), true));
            var c = new ServiceContainer()) {
            var type = loader.loadClass("fixture.Main");
            var plan = CompiledPlans.find(type).orElseThrow();
            assertTrue(plan.supports(CompiledServicePlan.Phase.CONSTRUCT));
            assertFalse(plan.supports(CompiledServicePlan.Phase.INJECT));
            assertTrue(plan.supports(CompiledServicePlan.Phase.EXPORT));
            c.register(String.class, "v", "ok");
            c.create(type);
            assertEquals("ok1", c.require(String.class, "out"));
        }
    }

    @Test
    void sourceOnlyMarkerAndNoProcessorFallback() throws Exception {
        var s = src("@ServiceComponent public class Main { public Main(){} }");
        var generated = compile(Map.of("fixture.Main", s), true);
        var plain = compile(Map.of("fixture.Main", s), false);
        try (var a = loader(generated);
            var b = loader(plain);
            var c = new ServiceContainer()) {
            var first = a.loadClass("fixture.Main");
            var second = b.loadClass("fixture.Main");
            assertNotSame(first, second);
            assertTrue(CompiledPlans.find(first).isPresent());
            assertTrue(CompiledPlans.find(second).isEmpty());
            assertEquals(0, first.getDeclaredAnnotations().length);
            assertEquals(first, c.create(first).getClass());
            assertEquals(second, c.create(second).getClass());
        }
    }

    @Test
    void separateClassloaderGenerationsNeverReuseCompanions() throws Exception {
        var first = src("public class Main { @Register(identifier=\"value\") String v=\"first\"; }");
        var second = src("public class Main { @Register(identifier=\"value\") String v=\"second\"; }");
        try (var a = loader(compile(Map.of("fixture.Main", first), true));
            var b = loader(compile(Map.of("fixture.Main", second), true));
            var c = new ServiceContainer();
            var d = new ServiceContainer()) {
            var x = a.loadClass("fixture.Main");
            var y = b.loadClass("fixture.Main");
            var px = CompiledPlans.find(x).orElseThrow();
            var py = CompiledPlans.find(y).orElseThrow();
            assertSame(x, px.type());
            assertSame(y, py.type());
            assertNotSame(px.getClass(), py.getClass());
            c.create(x);
            d.create(y);
            assertEquals("first", c.require(String.class, "value"));
            assertEquals("second", d.require(String.class, "value"));
        }
    }

    @Test
    void staticRegistrationNullFieldsAndProviderFailureHaveSameSemantics() throws Exception {
        var s = src(
            """
                public class Main {
                    @Register(identifier="constant") static long n=4;
                    @Register(identifier="absent") String missing;
                    @Register(identifier="bad") String value() { return null; }
                }
                """
        );
        try (var loader = loader(compile(Map.of("fixture.Main", s), true));
            var c = new ServiceContainer()) {
            var type = loader.loadClass("fixture.Main");
            assertTrue(
                CompiledPlans.find(type)
                    .orElseThrow()
                    .supports(CompiledServicePlan.Phase.EXPORT)
            );
            assertThrows(ServiceResolutionException.class, () -> c.create(type));
            assertTrue(c.snapshot().isEmpty());
        }
        var good = s.replace("return null;", "return \"present\";");
        try (var loader = loader(compile(Map.of("fixture.Main", good), true));
            var c = new ServiceContainer()) {
            c.create(loader.loadClass("fixture.Main"));
            assertEquals(4L, c.require(long.class, "constant"));
            assertTrue(c.find(String.class, "absent").isEmpty());
            assertEquals("present", c.require(String.class, "bad"));
        }
    }

    @Test
    void preservesCauseAndDoesNotExportPartialBindings() throws Exception {
        var s = src(
            """
                public class Main {
                    @Register(identifier="would-export") String v="yes";
                    @Implement void inject() throws java.io.IOException { throw new java.io.IOException("bad"); }
                }
                """
        );
        try (var loader = loader(compile(Map.of("fixture.Main", s), true));
            var c = new ServiceContainer()) {
            var type = loader.loadClass("fixture.Main");
            var error = assertThrows(ServiceResolutionException.class, () -> c.create(type));
            assertInstanceOf(IOException.class, error.getCause());
            assertTrue(c.snapshot().isEmpty());
        }
    }

    @Test
    void handlesEscapedNamedKeysArraysVarargsGenericsAndNestedClasses() throws Exception {
        var s = src(
            """
                public class Main {
                    @ServiceComponent public static class Nested {
                        @Implement(identifier="list") java.util.List<String> values;
                        @Register(identifier="a\\n\\\"b\\\\c") String out;
                        @Implement public Nested(@Implement(identifier="array") String... args) { out=args[0]; }
                    }
                }
                """
        );
        try (var loader = loader(compile(Map.of("fixture.Main", s), true));
            var c = new ServiceContainer()) {
            var type = loader.loadClass("fixture.Main$Nested");
            var p = CompiledPlans.find(type).orElseThrow();
            assertTrue(p.supports(CompiledServicePlan.Phase.CONSTRUCT));
            assertTrue(p.supports(CompiledServicePlan.Phase.INJECT));
            c.register(String[].class, "array", new String[] { "ok" });
            c.register(List.class, "list", List.of("value"));
            c.create(type);
            assertEquals("ok", c.require(String.class, "a\n\"b\\c"));
        }
    }

    private void invalid(String body, String message) throws Exception {
        var result = compile(Map.of("fixture.Main", src(body)), true);
        assertFalse(result.ok, result.diagnostics);
        assertTrue(result.diagnostics.contains(message), result.diagnostics);
    }

    @Test
    void rejectsInvalidSignaturesIdentifiersAndDuplicateExports() throws Exception {
        invalid("public class Main { @Implement static String bad; }", "non-static, non-final");
        invalid("public class Main { @Implement final String bad=\"\"; }", "non-static, non-final");
        invalid("public class Main { @Implement String bad(){return \"\";} }", "instance void");
        invalid("public class Main { @Register void bad(){} }", "no-argument, non-void");
        invalid(
            "public class Main { @Register String bad(int n){return \"\";} }",
            "no-argument, non-void"
        );
        invalid(
            "public class Main { @Implement(identifier=\"x\") void bad(String a,String b){} }",
            "exactly one parameter"
        );
        invalid(
            "public class Main { @Register String a; @Register String b; }",
            "Duplicate @Register binding"
        );
        invalid("public class Main { @Register Void a; }", "Void is not a service contract");
    }

    @Test
    void detectsAmbiguousConstructorsAndExplicitNonConcreteTypes() throws Exception {
        invalid(
            "public class Main { @Implement Main(int x){} @Implement Main(String x){} }",
            "Multiple @Implement"
        );
        invalid(
            "public class Main { Main(@Implement int x){} Main(@Implement String x){} }",
            "Ambiguous injectable"
        );
        invalid("@ServiceComponent public abstract class Main {}", "concrete class");
        invalid(
            "@ServiceComponent public class Main { Main(int x){} }",
            "No injectable constructor"
        );
    }

    @Test
    void cyclesAreWarningsByDefaultAndCanBeStrict() throws Exception {
        var sources = Map.of(
            "fixture.A",
            src("public class A { @Implement B b; }"),
            "fixture.B",
            src("public class B { @Implement A a; }")
        );
        var warning = compile(sources, true);
        assertTrue(warning.ok, warning.diagnostics);
        assertTrue(
            warning.diagnostics.contains("Potential circular local injection"),
            warning.diagnostics
        );
        var strict = compile(sources, true, "-Ameteor.container.strictCycles=true");
        assertFalse(strict.ok, strict.diagnostics);
        assertTrue(
            strict.diagnostics.contains("Potential circular local injection"),
            strict.diagnostics
        );
    }

    @Test
    void typedFactoryWorksWithoutPublishingAndConcurrentLegacyFetchCreatesOnce() throws Exception {
        var s = src(
            """
                @ServiceComponent public class Main {
                    public static final java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
                    @Register(identifier="export") String export="value";
                    Main(){ calls.incrementAndGet(); }
                }
                """
        );
        try (var loader = loader(compile(Map.of("fixture.Main", s), true));
            var c = new ServiceContainer();
            var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var type = loader.loadClass("fixture.Main");
            var plan = CompiledPlans.find(type).orElseThrow();
            assertSame(type, plan.create(c).getClass());
            assertTrue(c.snapshot().isEmpty());
            var legacy = new Implements();
            try {
                var futures = new ArrayList<Future<?>>();
                for (int i = 0; i < 50; i++) {
                    futures.add(executor.submit(() -> legacy.resolve(type, "once")));
                }
                var first = futures.getFirst().get(5, TimeUnit.SECONDS);
                for (var f : futures) {
                    assertSame(first, f.get(5, TimeUnit.SECONDS));
                }
                assertEquals(
                    2,
                    ((java.util.concurrent.atomic.AtomicInteger) type.getField("calls").get(null))
                        .get()
                );
                assertEquals(
                    "value",
                    legacy.fetchClass(String.class, "export", EmptyImplementAction.NULL)
                );
            } finally {
                legacy.container().close();
            }
        }
    }
}
