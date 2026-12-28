package me.blueslime.meteor.storage.javac;

import me.blueslime.meteor.storage.interfaces.StorageObject;
import me.blueslime.meteor.storage.processor.StorageModelProcessor;
import me.blueslime.meteor.storage.codec.StorageCodec;
import me.blueslime.meteor.serialization.api.DataValue;
import me.blueslime.meteor.core.api.NamespacedKey;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class StorageCompilerTest {
    @TempDir
    Path dir;

    private static String javaBinary(String name) {
        return Path.of(
            System.getProperty("java.home"),
            "bin",
            name + (System.getProperty("os.name").startsWith("Windows") ? ".exe" : "")
        )
            .toString();
    }

    private record Result(
        int exit,
        String output
    ) {}

    private Result run(List<String> command) throws Exception {
        Path log = Files.createTempFile(dir, "process", ".log");
        Process p = new ProcessBuilder(command)
            .redirectErrorStream(true)
            .redirectOutput(log.toFile())
            .start();
        if (!p.waitFor(30, TimeUnit.SECONDS)) {
            p.destroyForcibly();
            fail("Compiler/test process exceeded 30 seconds");
        }
        return new Result(p.exitValue(), Files.readString(log));
    }

    private static String location(Class<?> clazz) throws URISyntaxException {
        return Path.of(clazz.getProtectionDomain().getCodeSource().getLocation().toURI())
            .toString();
    }

    private Result compile(String name, String source, boolean plugin, boolean lint)
        throws Exception {
        Path file = dir.resolve(name + ".java");
        Files.writeString(file, source);
        var cmd = new ArrayList<String>();
        cmd.add(javaBinary("javac"));
        if (plugin) {
            for (String suffix : List.of("api", "code", "tree", "util")) {
                cmd.add(
                    "-J--add-exports=jdk.compiler/com.sun.tools.javac."
                        + suffix
                        + "=ALL-UNNAMED"
                );
            }
        }
        String codecClasspath = String.join(
            File.pathSeparator,
            location(StorageObject.class),
            location(StorageCodec.class),
            location(DataValue.class),
            location(NamespacedKey.class)
        );
        cmd.addAll(List.of("--release", "25", "-classpath", codecClasspath, "-d", dir.toString()));
        var paths = new ArrayList<String>();
        if (plugin) {
            paths.add(
                Path.of(location(StorageCompilerTest.class))
                    .getParent()
                    .resolve("classes")
                    .toString()
            );
            cmd.add("-Xplugin:MeteorStorage");
        }
        if (lint) {
            paths.add(location(StorageModelProcessor.class));
            paths.add(location(StorageObject.class));
            paths.add(location(StorageCodec.class));
            paths.add(location(DataValue.class));
            paths.add(location(NamespacedKey.class));
            cmd.addAll(List.of("-processor", StorageModelProcessor.class.getName()));
        }
        if (!paths.isEmpty()) {
            cmd.addAll(List.of("-processorpath", String.join(File.pathSeparator, paths)));
        } else {
            cmd.add("-proc:none");
        }
        cmd.add(file.toString());
        return run(cmd);
    }

    @Test
    void generatesAndRunsWithoutCompilerOnRuntimeClasspath() throws Exception {
        var result = compile(
            "Example",
            """
                import java.util.List;
                import me.blueslime.meteor.storage.interfaces.StorageEntity;
                import me.blueslime.meteor.storage.interfaces.StorageIdentifier;
                import me.blueslime.meteor.storage.interfaces.StorageKey;
                import me.blueslime.meteor.storage.interfaces.StorageIgnore;
                import me.blueslime.meteor.storage.interfaces.StorageObject;
                @StorageEntity public class Example implements StorageObject {
                    @StorageIdentifier private String username;
                    @StorageKey(defaultValue="player") private String rank = "player";
                    private boolean isOnline;
                    private int wins;
                    private List<String> data;
                    @StorageIgnore private final int local = 2;
                    private static int shared;
                    public int getWins() { return wins + 1; }
                    public static void main(String[] args) throws Exception {
                        var e = new Example();
                        e.setRank("vip"); e.setOnline(true); e.setWins(5);
                        e.setData(List.of("x"));
                        if (!e.getRank().equals("vip") || !e.isOnline() || e.getWins() != 6
                            || e.getLocal() != 2 || !e.getData().equals(List.of("x"))) throw new AssertionError();
                        for (var m : Example.class.getDeclaredMethods()) {
                            if (List.of("setUsername","setLocal","getShared","setShared").contains(m.getName()))
                                throw new AssertionError(m);
                        }
                    }
                }
                """,
            true,
            true
        );
        assertEquals(0, result.exit(), result.output());
        var executed = run(
            List.of(
                javaBinary("java"),
                "-cp",
                dir + File.pathSeparator + location(StorageObject.class),
                "Example"
            )
        );
        assertEquals(0, executed.exit(), executed.output());
    }

    @Test
    void portableValidationRejectsDuplicateKeysForOptIn() throws Exception {
        var result = compile(
            "Invalid",
            """
                import me.blueslime.meteor.storage.interfaces.StorageEntity;
                import me.blueslime.meteor.storage.interfaces.StorageIdentifier;
                import me.blueslime.meteor.storage.interfaces.StorageKey;
                import me.blueslime.meteor.storage.interfaces.StorageObject;
                @StorageEntity public class Invalid implements StorageObject {
                    @StorageIdentifier String username;
                    @StorageKey(key="same") String a;
                    @StorageKey(key="same") String b;
                }
                """,
            true,
            true
        );
        assertNotEquals(0, result.exit());
        assertTrue(result.output().contains("Duplicate persistent key: same"), result.output());
    }

    @Test
    void legacyModelsWarnWithoutChangingExistingCode() throws Exception {
        var result = compile(
            "Legacy",
            """
                import me.blueslime.meteor.storage.interfaces.StorageObject;
                import me.blueslime.meteor.storage.interfaces.StorageKey;
                public class Legacy implements StorageObject {
                    @StorageKey(key="same") private String a;
                    @StorageKey(key="same") private String b;
                }
                """,
            false,
            true
        );
        assertEquals(0, result.exit(), result.output());
        assertTrue(result.output().contains("Duplicate persistent key: same"), result.output());
    }

    @Test
    void consumerDoesNotGetAccessorsFromAptAlone() throws Exception {
        var result = compile(
            "NoPlugin",
            """
                import me.blueslime.meteor.storage.interfaces.StorageEntity;
                import me.blueslime.meteor.storage.interfaces.StorageIdentifier;
                import me.blueslime.meteor.storage.interfaces.StorageObject;
                @StorageEntity public class NoPlugin implements StorageObject {
                    @StorageIdentifier String name;
                    String rank;
                    public static void main(String[] args) { new NoPlugin().getRank(); }
                }
                """,
            false,
            true
        );
        assertNotEquals(0, result.exit(), "APT cannot add methods to the existing source class");
        assertTrue(result.output().contains("getRank"), result.output());
    }

    @Test
    void generatesConstructorsAndBuilderWithLegacyMetadata() throws Exception {
        var result = compile(
            "Player",
            """
                import java.util.List;
                import me.blueslime.meteor.storage.interfaces.StorageEntity;
                import me.blueslime.meteor.storage.interfaces.*;
                @StorageEntity(autoConstructor=true, noArgsConstructor=true, builder=true)
                public class Player implements StorageObject {
                    @StorageIdentifier private String username;
                    @StorageKey(key="current_rank", defaultValue="member", optional=true)
                    private String rank = "player";
                    @StorageKey(defaultValue="5") private long wins;
                    private boolean online;
                    private List<String> modes;
                    @StorageIgnore private int local = 13;
                    private static int shared;
                    public Player(String username) { this.username = username; }
                    public static void main(String[] args) throws Exception {
                        var full = new Player("full", "vip", 9L, true, List.of("x"));
                        var shortForm = new Player("short");
                        var empty = new Player();
                        var built = Player.builder().username("builder").online(true).modes(List.of("y")).build();
                        if (!full.getRank().equals("vip") || !shortForm.getUsername().equals("short")
                            || empty.getUsername() != null || !built.getRank().equals("player")
                            || built.getWins() != 5L || !built.isOnline() || built.getLocal() != 13
                            || !built.getModes().equals(List.of("y"))) throw new AssertionError();
                        var ctor = Player.class.getConstructor(String.class, String.class, long.class, boolean.class, List.class);
                        if (!ctor.isAnnotationPresent(StorageConstructor.class)) throw new AssertionError();
                        var p = ctor.getParameters();
                        if (!p[0].isAnnotationPresent(StorageIdentifier.class)
                            || !p[1].getAnnotation(StorageKey.class).key().equals("current_rank")
                            || !p[1].getAnnotation(StorageKey.class).optional()
                            || !p[1].getAnnotation(StorageKey.class).defaultValue().equals("member")
                            || !p[2].getAnnotation(StorageKey.class).key().equals("wins")
                            || !p[4].getAnnotation(StorageKey.class).key().equals("modes")) throw new AssertionError();
                        try { Player.builder().build(); throw new AssertionError(); }
                        catch (IllegalStateException expected) {}
                        try { Player.builder().username(null).build(); throw new AssertionError(); }
                        catch (NullPointerException expected) {}
                    }
                }
                """,
            true,
            true
        );
        assertEquals(0, result.exit(), result.output());
        var executed = run(
            List.of(
                javaBinary("java"),
                "-cp",
                dir + File.pathSeparator + location(StorageObject.class),
                "Player"
            )
        );
        assertEquals(0, executed.exit(), executed.output());
    }

    @Test
    void manualFullConstructorIsReusedByBuilder() throws Exception {
        var result = compile(
            "Manual",
            """
                import me.blueslime.meteor.storage.interfaces.StorageEntity;
                import me.blueslime.meteor.storage.interfaces.*;
                @StorageEntity(autoConstructor=true, builder=true)
                public class Manual implements StorageObject {
                    @StorageIdentifier private final String name;
                    private String rank;
                    @StorageConstructor public Manual(@StorageIdentifier String name, @StorageKey(key="rank") String rank) {
                        this.name = name;
                        this.rank = rank + "!";
                    }
                    public Manual(String name) { this(name, "player"); }
                    public static void main(String[] args) {
                        if (!Manual.builder().name("x").rank("vip").build().getRank().equals("vip!"))
                            throw new AssertionError();
                        if (Manual.class.getConstructors().length != 2) throw new AssertionError();
                    }
                }
                """,
            true,
            true
        );
        assertEquals(0, result.exit(), result.output());
        var executed = run(
            List.of(
                javaBinary("java"),
                "-cp",
                dir + File.pathSeparator + location(StorageObject.class),
                "Manual"
            )
        );
        assertEquals(0, executed.exit(), executed.output());
    }

    @Test
    void complexInitializersRequireExplicitBuilderValueAndPrimitiveIdentifierCanBeZero()
        throws Exception {
        var result = compile(
            "Complex",
            """
                import me.blueslime.meteor.storage.interfaces.StorageEntity;
                import me.blueslime.meteor.storage.interfaces.*;
                @StorageEntity(autoConstructor=true,builder=true)
                public class Complex implements StorageObject {
                    @StorageIdentifier private final int id;
                    private String text = new String("default");
                    public static void main(String[] args) {
                        try { Complex.builder().id(0).build(); throw new AssertionError(); }
                        catch (IllegalStateException expected) {}
                        if (Complex.builder().id(0).text("x").build().getId() != 0) throw new AssertionError();
                    }
                }
                """,
            true,
            true
        );
        assertEquals(0, result.exit(), result.output());
        var executed = run(
            List.of(
                javaBinary("java"),
                "-cp",
                dir + File.pathSeparator + location(StorageObject.class),
                "Complex"
            )
        );
        assertEquals(0, executed.exit(), executed.output());
    }

    @Test
    void reportsInvalidGenerationOptions() throws Exception {
        for (var entry : Map.of(
            "MissingFull",
            "builder=true",
            "Collision",
            "autoConstructor=true,builder=true",
            "Blank",
            "autoConstructor=true,noArgsConstructor=true",
            "InvalidDefault",
            "autoConstructor=true,builder=true"
        )
            .entrySet()) {
            String field = switch (entry.getKey()) {
            case "Collision" -> "public static class Builder {}";
            case "Blank" -> "private final String rank;";
            case "InvalidDefault" ->
                "@StorageKey(defaultValue=\"wrong\") private int rank;";
            default -> "private String rank;";
            };
            String diagnostic = switch (entry.getKey()) {
            case "Collision" -> "already declared";
            case "Blank" -> "blank final";
            case "InvalidDefault" -> "invalid builder defaultValue";
            default -> "builder requires autoConstructor";
            };
            var result = compile(
                entry.getKey(),
                """
                    import me.blueslime.meteor.storage.interfaces.StorageEntity;
                    import me.blueslime.meteor.storage.interfaces.*;
                    @StorageEntity(%s) public class %s implements StorageObject {
                        @StorageIdentifier private String id;
                        %s
                    }
                    """
                    .formatted(entry.getValue(), entry.getKey(), field),
                true,
                true
            );
            assertNotEquals(0, result.exit(), result.output());
            assertTrue(result.output().contains(diagnostic), result.output());
        }
    }

    @Test
    void astAccessorsAndStandardGeneratedCodecCoexist() throws Exception {
        var result = compile(
            "Typed",
            """
                import me.blueslime.meteor.storage.interfaces.StorageEntity;
                import me.blueslime.meteor.storage.interfaces.StorageIdentifier;
                import me.blueslime.meteor.storage.interfaces.StorageCodecModel;
                import me.blueslime.meteor.storage.interfaces.StorageObject;
                import me.blueslime.meteor.serialization.api.DataValue;
                @StorageEntity(autoConstructor=true, builder=true)
                @StorageCodecModel(collection="test:typed")
                public class Typed implements StorageObject {
                    @StorageIdentifier private String id;
                    private int wins;
                    public static void main(String[] args) {
                        var value=Typed.builder().id("player").wins(4).build();
                        var codec=TypedStorageCodec.INSTANCE;
                        var doc=codec.encode(value);
                        if (!doc.get("wins").orElseThrow().equals(DataValue.number(4))) throw new AssertionError(doc);
                        var decoded=codec.decode(doc);
                        if(!decoded.getId().equals("player")||decoded.getWins()!=4)throw new AssertionError();
                    }
                }
                """,
            true,
            true
        );
        assertEquals(0, result.exit(), result.output());
        var executed = run(
            List.of(
                javaBinary("java"),
                "-cp",
                String.join(
                    File.pathSeparator,
                    dir.toString(),
                    location(StorageObject.class),
                    location(StorageCodec.class),
                    location(DataValue.class),
                    location(NamespacedKey.class)
                ),
                "Typed"
            )
        );
        assertEquals(0, executed.exit(), executed.output());
    }

    @Test
    void builderAndGeneratedCodecShareComplexDefaultsAndIgnoreTransient() throws Exception {
        var result = compile(
            "TypedDefaults",
            """
                import java.math.BigInteger;
                import java.util.UUID;
                import me.blueslime.meteor.storage.interfaces.StorageEntity;
                import me.blueslime.meteor.storage.interfaces.StorageCodecModel;
                import me.blueslime.meteor.storage.interfaces.StorageIdentifier;
                import me.blueslime.meteor.storage.interfaces.StorageKey;
                import me.blueslime.meteor.storage.interfaces.StorageObject;
                @StorageEntity(autoConstructor=true,builder=true)
                @StorageCodecModel(collection="test:typed-defaults")
                public class TypedDefaults implements StorageObject {
                    @StorageIdentifier private String id;
                    @StorageKey(defaultValue="123456789012345678901") private BigInteger large;
                    @StorageKey(defaultValue="7bbddde0-552d-4ef8-8f49-cf0eb848e31b") private UUID token;
                    private transient int local;
                    public static void main(String[] args){
                        var entity=TypedDefaults.builder().id("a").build();
                        if(!entity.getLarge().equals(new BigInteger("123456789012345678901")))throw new AssertionError();
                        entity.setLocal(10);
                        var codec=TypedDefaultsStorageCodec.INSTANCE;
                        var doc=codec.encode(entity);
                        if(doc.values().containsKey("local"))throw new AssertionError();
                        var decoded=codec.decode(me.blueslime.meteor.serialization.api.DataValue.object(java.util.Map.of("_id",me.blueslime.meteor.serialization.api.DataValue.string("a"))));
                        if(!decoded.getLarge().equals(entity.getLarge())||!decoded.getToken().equals(entity.getToken()))throw new AssertionError();
                    }
                }
                """,
            true,
            true
        );
        assertEquals(0, result.exit(), result.output());
        var executed = run(
            List.of(
                javaBinary("java"),
                "-cp",
                String.join(
                    File.pathSeparator,
                    dir.toString(),
                    location(StorageObject.class),
                    location(StorageCodec.class),
                    location(DataValue.class),
                    location(NamespacedKey.class)
                ),
                "TypedDefaults"
            )
        );
        assertEquals(0, executed.exit(), executed.output());
    }
}
