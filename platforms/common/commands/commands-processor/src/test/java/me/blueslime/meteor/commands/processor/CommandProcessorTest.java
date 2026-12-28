package me.blueslime.meteor.commands.processor;

import me.blueslime.meteor.commands.annotations.*;
import me.blueslime.meteor.commands.api.*;
import me.blueslime.meteor.core.api.NamespacedKey;
import javax.tools.*;
import java.net.URLClassLoader;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class CommandProcessorTest {
    @TempDir
    Path root;

    private record Compilation(
        boolean ok,
        List<Diagnostic<? extends JavaFileObject>> diagnostics,
        Path classes
    ) {}

    private Compilation compile(String name, String code) throws Exception {
        var compiler = ToolProvider.getSystemJavaCompiler();
        var diagnostics = new DiagnosticCollector<JavaFileObject>();
        var path = root.resolve(name);
        Files.createDirectories(path);
        Path source = path.resolve(name + ".java");
        Files.writeString(source, code);
        Path classes = Files.createDirectory(path.resolve("classes"));
        try (var manager = compiler.getStandardFileManager(diagnostics, null, null)) {
            var task = compiler.getTask(
                null,
                manager,
                diagnostics,
                List.of(
                    "--release",
                    "25",
                    "-classpath",
                    System.getProperty("java.class.path"),
                    "-d",
                    classes.toString()
                ),
                null,
                manager.getJavaFileObjects(source)
            );
            task.setProcessors(List.of(new CommandProcessor()));
            return new Compilation(task.call(), diagnostics.getDiagnostics(), classes);
        }
    }

    @Test
    void generatedDirectExecutorUsesSourceNamesWithoutParametersAndSelectsExactOverload()
        throws Exception {
        var compiled = compile(
            "Demo",
            """
                package examples;
                import me.blueslime.meteor.commands.annotations.*;
                import me.blueslime.meteor.commands.api.*;
                import java.util.Optional;
                @Command(namespace="test",value="demo",children=Demo.Child.class)
                public class Demo {
                    @Executor(Executor.Lane.CALLER)
                    String call(@CommandSender CommandSource source,int maxCount,@Suggestions({"one","two"}) Optional<String> label){
                        return source.identity()+":"+maxCount+":"+label.orElse("none");
                    }
                    String call(CommandSource source,Integer maxCount,Optional<String> label){throw new AssertionError("wrong overload");}
                    @Subcommand("child") public static class Child {
                        @Executor private String run(@Name("text") String text){return "private:"+text;}
                    }
                }
                """
        );
        assertTrue(compiled.ok(), compiled.diagnostics().toString());
        assertTrue(
            Files.isRegularFile(
                compiled.classes().resolve("examples/Demo__MeteorCommandExecutor.class")
            )
        );
        assertFalse(
            Files.exists(
                compiled.classes()
                    .resolve("examples/Demo$Child__MeteorCommandExecutor.class")
            )
        );
        try (var loader = new URLClassLoader(
            new java.net.URL[] { compiled.classes().toUri().toURL() },
            getClass().getClassLoader()
        )) {
            var obj = loader.loadClass("examples.Demo").getConstructor().newInstance();
            var definition = new AnnotatedCommands(ArgumentRegistry.standard()).compile(obj);
            var endpoint = definition.root().endpoint().orElseThrow();
            assertEquals("max-count", endpoint.arguments().getFirst().key().name());
            assertEquals("label", endpoint.arguments().getLast().key().name());
            var source = new CommandSource() {
                public String identity() {
                    return "caller";
                }

                public Kind kind() {
                    return Kind.PLAYER;
                }

                public boolean hasPermission(String p) {
                    return true;
                }
            };
            var values = ArgumentValues.of(Map.of(endpoint.arguments().getFirst().key(), 17));
            var context = new CommandContext(
                source,
                NamespacedKey.parse("test:demo"),
                List.of("demo"),
                values,
                () -> false
            );
            assertEquals(List.of("caller:17:none"), endpoint.handler().execute(context).messages());
            var child = definition.root().child("child").orElseThrow().endpoint().orElseThrow();
            var childContext = new CommandContext(
                source,
                NamespacedKey.parse("test:demo"),
                List.of("demo", "child"),
                ArgumentValues.of(Map.of(child.arguments().getFirst().key(), "ok")),
                () -> false
            );
            assertEquals(List.of("private:ok"), child.handler().execute(childContext).messages());
        }
    }

    @Test
    void rejectsInvalidOrderGreedyAndDuplicateExecutors() throws Exception {
        var invalid = compile(
            "Invalid",
            """
                import me.blueslime.meteor.commands.annotations.*;
                @Command(namespace="test",value="invalid")
                class Invalid {
                    @Executor void run(@OptionalArgument String option,int required,@Greedy String first,String last){}
                }
                """
        );
        assertFalse(invalid.ok());
        String text = invalid.diagnostics().toString();
        assertTrue(text.contains("Required argument follows optional"), text);
        assertTrue(text.contains("Greedy argument must be final"), text);
        var duplicate = compile(
            "Duplicate",
            """
                import me.blueslime.meteor.commands.annotations.*;
                @Command(namespace="test",value="duplicate") class Duplicate {
                    @Executor void a(){} @Executor void b(){}
                }
                """
        );
        assertFalse(duplicate.ok());
        assertTrue(duplicate.diagnostics().toString().contains("Exactly one"));
    }

    @Test
    void rejectsStaticChildCycleAndAliasCollision() throws Exception {
        var invalid = compile(
            "Tree",
            """
                import me.blueslime.meteor.commands.annotations.*;
                @Command(namespace="test",value="tree",children={Tree.A.class,Tree.B.class}) class Tree {
                    @Subcommand(value="alpha",aliases="b",children=A.class) static class A {@Executor void run(){}}
                    @Subcommand("b") static class B {@Executor void run(){}}
                }
                """
        );
        assertFalse(invalid.ok());
        String text = invalid.diagnostics().toString();
        assertTrue(text.contains("Duplicate child route"), text);
        assertTrue(text.contains("class cycle"), text);
    }
}
