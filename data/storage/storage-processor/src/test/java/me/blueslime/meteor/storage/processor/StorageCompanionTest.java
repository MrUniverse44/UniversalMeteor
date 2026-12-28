package me.blueslime.meteor.storage.processor;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.serialization.api.DataValue;
import me.blueslime.meteor.storage.interfaces.StorageObject;
import me.blueslime.meteor.storage.codec.StorageCodec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import javax.tools.ToolProvider;
import java.io.*;
import java.net.URLClassLoader;
import java.nio.file.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class StorageCompanionTest {
    @TempDir
    Path dir;

    record Compilation(
        int code,
        String output,
        Path classes,
        Path generated
    ) {}

    Compilation compile(String name, String source) throws Exception {
        var folder = Files.createTempDirectory(dir, "compile-");
        var file = folder.resolve(name + ".java");
        Files.writeString(file, source);
        var classes = Files.createDirectory(folder.resolve("classes"));
        var generated = Files.createDirectory(folder.resolve("generated"));
        var paths = new LinkedHashSet<String>();
        for (var type : List.of(
            NamespacedKey.class,
            DataValue.class,
            StorageObject.class,
            StorageCodec.class,
            StorageModelProcessor.class
        )) {
            paths.add(
                Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI())
                    .toString()
            );
        }
        String cp = String.join(File.pathSeparator, paths);
        var output = new ByteArrayOutputStream();
        int code = ToolProvider.getSystemJavaCompiler()
            .run(
                null,
                output,
                output,
                "--release",
                "25",
                "-parameters",
                "-cp",
                cp,
                "-processorpath",
                cp,
                "-processor",
                StorageModelProcessor.class.getName(),
                "-s",
                generated.toString(),
                "-d",
                classes.toString(),
                file.toString()
            );
        return new Compilation(code, output.toString(), classes, generated);
    }

    @Test
    void actualGeneratedRecordCompanionRunsWithoutReflection() throws Exception {
        var result = compile(
            "Account",
            """
                package test;
                import java.util.*;
                import me.blueslime.meteor.storage.interfaces.*;
                @StorageCodecModel(collection="test:accounts")
                public record Account(@StorageIdentifier String id,@StorageKey(key="balance",optional=true,defaultValue="12") int amount,
                  List<String> labels,@StorageIgnore String privateNote) implements StorageObject {}
                """
        );
        assertEquals(0, result.code, result.output);
        String generated = Files.readString(result.generated.resolve("test/AccountStorageCodec.java"));
        assertTrue(generated.contains("new test.Account"));
        assertFalse(generated.contains("java.lang.reflect"));
        try (var loader = new URLClassLoader(
            new java.net.URL[] { result.classes.toUri().toURL() },
            getClass().getClassLoader()
        )) {
            var raw = loader.loadClass("test.AccountStorageCodec").getField("INSTANCE").get(null);
            @SuppressWarnings("unchecked")
            var codec = (StorageCodec<Object, String>) raw;
            var document = DataValue.object(
                Map.of(
                    "_id",
                    DataValue.string("one"),
                    "labels",
                    DataValue.array(List.of(DataValue.string("vip")))
                )
            );
            Object account = codec.decode(document);
            var encoded = codec.encode(account);
            assertEquals(DataValue.number(12), encoded.get("balance").orElseThrow());
            assertTrue(encoded.get("privateNote").isEmpty());
            assertEquals(StorageObject.class, account.getClass().getInterfaces()[0]);
        }
    }

    @Test
    void generatedClassUsesExplicitConstructorAndGetter() throws Exception {
        var result = compile(
            "Mutable",
            """
                package test;
                import me.blueslime.meteor.storage.interfaces.*;
                @StorageCodecModel(collection="test:class")
                public class Mutable implements StorageObject {
                    @StorageIdentifier private final String id;
                    private int balance;
                    @StorageConstructor public Mutable(@StorageIdentifier String id){this.id=id;}
                    public String getId(){return id;}
                    public int getBalance(){return balance;}
                    public void setBalance(int value){balance=value;}
                }
                """
        );
        assertEquals(0, result.code, result.output);
        try (var loader = new URLClassLoader(
            new java.net.URL[] { result.classes.toUri().toURL() },
            getClass().getClassLoader()
        )) {
            @SuppressWarnings("unchecked")
            var codec = (StorageCodec<Object, String>) loader.loadClass("test.MutableStorageCodec")
                .getField("INSTANCE")
                .get(null);
            var doc = DataValue.object(
                Map.of("_id", DataValue.string("x"), "balance", DataValue.number(42))
            );
            assertEquals(doc, codec.encode(codec.decode(doc)));
        }
    }

    @Test
    void generatedNestedArraysConcreteMapsInheritedGenericAccessorsAndAdapters() throws Exception {
        var result = compile(
            "Rich",
            """
                package test;
                import java.util.*;
                import me.blueslime.meteor.serialization.api.*;
                import me.blueslime.meteor.storage.interfaces.*;
                class Base<T> {
                    @StorageKey(key="old", indexedPaths={"n"}) private T value;
                    public T getValue(){return value;}
                    public void setValue(T value){this.value=value;}
                }
                @StorageCodecModel(collection="test:rich")
                public class Rich extends Base<Rich.Nested> implements StorageObject {
                    public record Nested(int n){}
                    public record Token(String v){}
                    public static final class Adapter implements Codec<Token>{
                        public DataValue encode(Token t){return DataValue.string(t.v());}
                        public Token decode(DataValue v){return new Token(Codecs.STRING.decode(v));}
                    }
                    @StorageIdentifier private final String id;
                    byte[] binary;
                    Map<Integer,ArrayList<Nested>> inventory;
                    @StorageKey(indexElements=true) int[] scores;
                    @StorageAdapter(Adapter.class) Token token;
                    @StorageKey(unique=me.blueslime.meteor.storage.api.UniquePolicy.ALIAS) String alias;
                    @StorageConstructor public Rich(@StorageIdentifier String id){this.id=id;}
                    public String getId(){return id;}
                }
                """
        );
        assertEquals(0, result.code, result.output);
        try (var loader = new URLClassLoader(
            new java.net.URL[] { result.classes.toUri().toURL() },
            getClass().getClassLoader()
        )) {
            @SuppressWarnings("unchecked")
            var codec = (StorageCodec<Object, String>) loader.loadClass("test.RichStorageCodec")
                .getField("INSTANCE")
                .get(null);
            var nested = DataValue.object(Map.of("n", DataValue.number(3)));
            var doc = DataValue.object(
                Map.of(
                    "_id",
                    DataValue.string("a"),
                    "old",
                    nested,
                    "binary",
                    DataValue.string("AAEC/w=="),
                    "inventory",
                    DataValue.object(Map.of("7", DataValue.array(List.of(nested)))),
                    "token",
                    DataValue.string("x"),
                    "alias",
                    DataValue.string("name"),
                    "scores",
                    DataValue.array(List.of(DataValue.number(7)))
                )
            );
            assertTrue(codec.schema().field("scores").arrayIndexed());
            assertEquals(
                List.of(new me.blueslime.meteor.storage.api.StoragePath(List.of("old", "n"))),
                codec.schema().field("old").pathIndexes()
            );
            assertEquals(doc, codec.encode(codec.decode(doc)));
        }
    }

    @Test
    void invalidGeneratedSchemaRejectedButLegacyValidationRemainsWarning() throws Exception {
        var bad = compile(
            "Bad",
            """
                import me.blueslime.meteor.storage.interfaces.*;
                @StorageCodecModel(collection="test:bad")
                public record Bad(@StorageIdentifier String id, @StorageKey(optional=true) int amount) implements StorageObject {}
                """
        );
        assertNotEquals(0, bad.code);
        assertTrue(bad.output.contains("Optional primitive"), bad.output);
        var unsupported = compile(
            "Unsupported",
            """
                import me.blueslime.meteor.storage.interfaces.*;
                @StorageCodecModel(collection="test:bad")
                public record Unsupported(@StorageIdentifier String id, Thread thread) implements StorageObject {}
                """
        );
        assertNotEquals(0, unsupported.code);
        assertTrue(unsupported.output.contains("No generated built-in codec"), unsupported.output);
        var legacy = compile(
            "Legacy",
            """
                import me.blueslime.meteor.storage.interfaces.*;
                public class Legacy implements StorageObject { @StorageKey(key="same") String a; @StorageKey(key="same") String b; }
                """
        );
        assertEquals(0, legacy.code, legacy.output);
        assertTrue(legacy.output.contains("Duplicate persistent key"), legacy.output);
    }
}
