package me.blueslime.meteor.quality.architecture;

import java.lang.classfile.ClassFile;
import java.lang.classfile.constantpool.ClassEntry;
import java.nio.file.*;
import java.util.*;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** Checks compiled main bytecode, not just Maven declarations. */
class ModuleBoundaryTest {
    private static Path root() {
        Path p = Path.of("").toAbsolutePath();
        while (p != null && !Files.isRegularFile(p.resolve("tools/verify-reactor.py"))) {
            p = p.getParent();
        }
        if (p == null) {
            throw new IllegalStateException("Meteor reactor not found");
        }
        return p;
    }

    private static List<Path> mainClasses() throws Exception {
        Path root = root();
        try (Stream<Path> files = Files.walk(root)) {
            return files.filter(Files::isRegularFile)
                .filter(p -> p.toString().endsWith(".class"))
                .filter(
                    p -> root.relativize(p)
                        .toString()
                        .replace('\\', '/')
                        .contains("/target/classes/")
                )
                .filter(p -> !root.relativize(p).startsWith("tools"))
                .toList();
        }
    }

    @Test
    void eachOwnedClassHasExactlyOneModule() throws Exception {
        List<Path> files = mainClasses();
        assumeTrue(
            !files.isEmpty(),
            "Compile reactor modules before architecture bytecode checks."
        );
        Map<String, Path> owners = new HashMap<>();
        for (Path p : files) {
            var model = ClassFile.of().parse(p);
            String name = model.thisClass().asInternalName();
            if (!name.startsWith("me/blueslime/meteor/")) {
                continue;
            }
            assertEquals(69, model.majorVersion(), p.toString());
            assertNull(
                owners.putIfAbsent(name, p),
                () -> "Duplicate class " + name + ": " + owners.get(name) + " / " + p
            );
        }
        assertFalse(owners.isEmpty());
    }

    @Test
    void neutralBytecodeMustNotLoadPlatformSdkClasses() throws Exception {
        var files = mainClasses();
        assumeTrue(
            !files.isEmpty(),
            "Compile reactor modules before architecture bytecode checks."
        );
        List<String> neutral = List.of(
            "foundation/",
            "data/",
            "messaging/",
            "declarative/",
            "minecraft/",
            "platforms/common/",
            "compute/",
            "integrations/valkey-client/"
        );
        List<String> blocked = List.of(
            "org/bukkit/",
            "io/papermc/paper/",
            "com/velocitypowered/api/",
            "org/spongepowered/api/",
            "net/minecraft/",
            "net/minecraftforge/",
            "net/neoforged/",
            "net/fabricmc/",
            "net/md_5/bungee/api/plugin/",
            "com/github/retrooper/packetevents/",
            "me/clip/placeholderapi/",
            "net/skinsrestorer/",
            "com/hypixel/hytale/",
            "ru/hytalemodding/lineage/",
            "com/viaversion/",
            "io/javalin/",
            "org/eclipse/jetty/"
        );
        for (Path p : files) {
            String path = root().relativize(p).toString().replace('\\', '/');
            if (neutral.stream().noneMatch(path::startsWith)) {
                continue;
            }
            for (var entry : ClassFile.of().parse(p).constantPool()) {
                if (entry instanceof ClassEntry ref) {
                    assertTrue(
                        blocked.stream().noneMatch(ref.asInternalName()::contains),
                        () -> p + " refers to platform SDK " + ref.asInternalName()
                    );
                }
            }
        }
    }
}
