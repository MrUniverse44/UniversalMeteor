package me.blueslime.meteor.core.api;

import org.junit.jupiter.api.Test;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import static org.junit.jupiter.api.Assertions.*;

class CoreApiTest {
    @Test
    void namespacedKeysAreStrictAndRoundTrip() {
        var key = NamespacedKey.parse("suitmc:storage/player_data");
        assertEquals("suitmc", key.namespace());
        assertEquals("storage/player_data", key.path());
        assertEquals(key, NamespacedKey.of("suitmc", "storage/player_data"));
        assertEquals("suitmc:storage/player_data/stats", key.child("stats").toString());
        assertEquals(key, NamespacedKey.parse(key.toString()));
        for (String invalid : List.of(
            "",
            "storage",
            ":player",
            "suitmc:",
            "suitmc:a:b",
            "SuitMC:player",
            "suitmc:Player",
            "suitmc:a//b",
            "suitmc:/a",
            "suitmc:a/",
            "suitmc:../b",
            "suitmc:a/./b",
            "suitmc:a/..",
            "suitmc:a b",
            " suitmc:a"
        )) {
            assertThrows(
                IllegalArgumentException.class,
                () -> NamespacedKey.parse(invalid),
                invalid
            );
        }
        assertThrows(IllegalArgumentException.class, () -> key.child("x/y"));
        assertThrows(NullPointerException.class, () -> NamespacedKey.parse(null));
    }

    @Test
    void keysHaveDeterministicOrderingConsistentWithEquality() {
        var sorted = new TreeSet<>(
            List.of(
                NamespacedKey.parse("z:a"),
                NamespacedKey.parse("a:z"),
                NamespacedKey.parse("a:b"),
                NamespacedKey.parse("a:b")
            )
        );
        assertEquals(List.of("a:b", "a:z", "z:a"), sorted.stream().map(Object::toString).toList());
        assertEquals(0, NamespacedKey.parse("a:b").compareTo(NamespacedKey.of("a", "b")));
    }

    @Test
    void semanticVersionsPreserveSnapshotAndBuildMetadata() {
        var v = MeteorVersion.parse("4.0.0-SNAPSHOT+git.0001");
        assertEquals(4, v.major());
        assertEquals(List.of("SNAPSHOT"), v.preRelease());
        assertEquals(List.of("git", "0001"), v.buildMetadata());
        assertTrue(v.isPreRelease());
        assertEquals(v, MeteorVersion.parse(v.toString()));
        assertFalse(v.isAtLeast(MeteorVersion.of(4, 0, 0)));
        assertTrue(MeteorVersion.of(4, 0, 0).isAtLeast(v));
        var left = MeteorVersion.parse("4.0.0+one");
        var right = MeteorVersion.parse("4.0.0+two");
        assertNotEquals(left, right);
        assertEquals(0, left.comparePrecedenceTo(right));
    }

    @Test
    void semanticVersionPrecedenceAndUnboundedPrereleaseNumbers() {
        var ordered = List.of(
            "1.0.0-alpha",
            "1.0.0-alpha.1",
            "1.0.0-alpha.beta",
            "1.0.0-beta",
            "1.0.0-beta.2",
            "1.0.0-beta.11",
            "1.0.0-rc.1",
            "1.0.0",
            "2.0.0"
        );
        for (int i = 1; i < ordered.size(); i++) {
            var before = MeteorVersion.parse(ordered.get(i - 1));
            var after = MeteorVersion.parse(ordered.get(i));
            assertTrue(before.comparePrecedenceTo(after) < 0);
            assertTrue(after.comparePrecedenceTo(before) > 0);
        }
        assertTrue(
            MeteorVersion.parse("1.0.0-999999999999999999999")
                .comparePrecedenceTo(
                    MeteorVersion.parse("1.0.0-1000000000000000000000")
                ) < 0
        );
        assertTrue(
            MeteorVersion.parse("1.10.0").comparePrecedenceTo(MeteorVersion.parse("1.2.9")) > 0
        );
    }

    @Test
    void invalidVersionsAreRejectedAndListsDefensivelyCopied() {
        for (String invalid : List.of(
            "v4.0.0",
            "4",
            "4.0",
            "04.0.0",
            "4.00.0",
            "4.0.01",
            "4.0.0-",
            "4.0.0+",
            "4.0.0-01",
            "4.0.0-rc..1",
            "4.0.0-rc.",
            "4.0.0+meta.",
            "4.0.0+meta+again",
            "4.0.0-ñ",
            "2147483648.0.0",
            "4.0.0 "
        )) {
            assertThrows(
                IllegalArgumentException.class,
                () -> MeteorVersion.parse(invalid),
                invalid
            );
        }
        assertThrows(IllegalArgumentException.class, () -> MeteorVersion.of(-1, 0, 0));
        var ids = new ArrayList<>(List.of("rc", "1"));
        var v = new MeteorVersion(4, 0, 0, ids, List.of());
        ids.clear();
        assertEquals(List.of("rc", "1"), v.preRelease());
        assertThrows(UnsupportedOperationException.class, () -> v.preRelease().add("2"));
    }

    @Test
    void identityAndDiagnosticCodeAreImmutableAndIndependent() {
        var identity = MeteorIdentity.of("pixelmotd:plugin", "4.0.0-SNAPSHOT");
        assertEquals("pixelmotd:plugin", identity.displayName());
        assertEquals("pixelmotd", identity.id().namespace());
        assertThrows(
            IllegalArgumentException.class,
            () -> new MeteorIdentity(identity.id(), identity.version(), " ")
        );
        var root = new IllegalStateException("root");
        var failure = new MeteorException(NamespacedKey.parse("meteor:example/failure"), "message", root);
        assertEquals("meteor:example/failure", failure.code().toString());
        assertSame(root, failure.getCause());
    }
}
