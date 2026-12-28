package me.blueslime.meteor.extensions.api;

import me.blueslime.meteor.core.api.*;
import org.junit.jupiter.api.Test;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class ExtensionApiTest {
    static final MeteorIdentity ID = MeteorIdentity.of("demo:status", "1.2.3");

    static ExtensionDescriptor descriptor() {
        return new ExtensionDescriptor(
            ID,
            "demo.Status",
            VersionRange.parse("[4.0.0-SNAPSHOT,5.0.0)"),
            7,
            Set.of("paper", "folia"),
            Set.of("demo.api"),
            List.of(
                new ExtensionDependency(
                    NamespacedKey.parse("demo:base"),
                    VersionRange.parse("[1.0.0,2.0.0)"),
                    true,
                    Set.of("base.api")
                )
            ),
            List.of(new HostDependency("Vault", false, Set.of("net.milkbowl.vault"))),
            List.of("Justin", "  Élodie, \\ author"),
            " First line\nsecond\t雪",
            "status",
            ReloadPolicy.HOT_RELOAD
        );
    }

    @Test
    void deterministicDescriptorRoundTripPreservesAllMetadata() {
        var specs = List.of(
            descriptor(),
            ExtensionDescriptor.simple(
                MeteorIdentity.of("demo:other", "2.0.0"),
                "demo.Other"
            )
        );
        var encoded = ExtensionDescriptorCodec.encode(specs);
        assertEquals(specs, ExtensionDescriptorCodec.decode(encoded, 10));
        assertArrayEquals(
            encoded,
            ExtensionDescriptorCodec.encode(ExtensionDescriptorCodec.decode(encoded, 10))
        );
        assertTrue(descriptor().supports("paper"));
        assertFalse(descriptor().supports("velocity"));
        assertTrue(specs.getLast().supports("anything"));
    }

    @Test
    void readsMinimalDescriptorAndRejectsUnknownDuplicateAndMalformedValues() {
        String valid = """
            format=1
            count=1
            extension.0.id=demo:status
            extension.0.version=1.2.3
            extension.0.name=Status
            extension.0.entrypoint=demo.Status
            """;
        assertEquals(
            ReloadPolicy.RESTART_REQUIRED,
            ExtensionDescriptorCodec.decode(valid.getBytes(StandardCharsets.UTF_8), 1)
                .getFirst()
                .reloadPolicy()
        );
        for (String bad : List.of(
            valid + "format=1\n",
            valid + "extension.0.typo=true\n",
            valid.replace("count=1", "count=2"),
            valid.replace("format=1", "format=9"),
            valid
                + "extension.0.hosts.count=1\nextension.0.hosts.0.name=Vault\nextension.0.hosts.0.optional=maybe\n"
        )) {
            assertThrows(
                IllegalArgumentException.class,
                () -> ExtensionDescriptorCodec.decode(bad.getBytes(StandardCharsets.UTF_8), 1),
                bad
            );
        }
        assertThrows(
            IllegalArgumentException.class,
            () -> ExtensionDescriptorCodec.decode(new byte[] { (byte) 0xC3, 0x28 }, 1)
        );
    }

    @Test
    void rejectsDuplicateIdsEntrypointsAndInvalidDependencies() {
        var first = descriptor();
        assertThrows(
            IllegalArgumentException.class,
            () -> ExtensionDescriptorCodec.encode(List.of(first, first))
        );
        var sameEntrypoint = ExtensionDescriptor.simple(
            MeteorIdentity.of("demo:other", "1.0.0"),
            first.entrypoint()
        );
        assertThrows(
            IllegalArgumentException.class,
            () -> ExtensionDescriptorCodec.encode(List.of(first, sameEntrypoint))
        );
        var self = new ExtensionDependency(ID.id(), VersionRange.any(), false, Set.of());
        assertThrows(
            IllegalArgumentException.class,
            () -> new ExtensionDescriptor(
                ID,
                "demo.Status",
                VersionRange.any(),
                0,
                Set.of(),
                Set.of(),
                List.of(self),
                List.of(),
                List.of(),
                "",
                "",
                ReloadPolicy.HOT_RELOAD
            )
        );
        var host = new HostDependency("Vault", false, Set.of());
        assertThrows(
            IllegalArgumentException.class,
            () -> new ExtensionDescriptor(
                ID,
                "demo.Status",
                VersionRange.any(),
                0,
                Set.of(),
                Set.of(),
                List.of(),
                List.of(host, host),
                List.of(),
                "",
                "",
                ReloadPolicy.HOT_RELOAD
            )
        );
    }

    @Test
    void versionRangesUseSemverPrecedenceAndExplicitBounds() {
        var range = VersionRange.parse("[1.0.0,2.0.0)");
        assertTrue(range.contains(MeteorVersion.parse("1.0.0+build")));
        assertTrue(range.contains(MeteorVersion.parse("1.9.0")));
        assertFalse(range.contains(MeteorVersion.parse("1.0.0-rc.1")));
        assertFalse(range.contains(MeteorVersion.parse("2.0.0")));
        assertTrue(VersionRange.parse("[1.0.0,)").contains(MeteorVersion.parse("10.0.0")));
        assertTrue(VersionRange.parse("(,2.0.0]").contains(MeteorVersion.parse("2.0.0")));
        assertTrue(VersionRange.parse("1.2.3+a").contains(MeteorVersion.parse("1.2.3+b")));
        assertThrows(IllegalArgumentException.class, () -> VersionRange.parse("[2.0.0,1.0.0)"));
        assertThrows(IllegalArgumentException.class, () -> VersionRange.parse("[,2.0.0)"));
        assertThrows(IllegalArgumentException.class, () -> VersionRange.parse("[1.0.0,1.0.0)"));
    }

    @Test
    void validationAndGenerationIdentityAreIndependentOfVersion() {
        assertNotEquals(ActivationId.create(ID.id()), ActivationId.create(ID.id()));
        assertThrows(
            IllegalArgumentException.class,
            () -> ExtensionNames.dataDirectory("../escape")
        );
        assertThrows(IllegalArgumentException.class, () -> ExtensionNames.dataDirectory("CON.txt"));
        assertThrows(
            IllegalArgumentException.class,
            () -> ExtensionNames.dataDirectory("folder/name")
        );
        assertThrows(IllegalArgumentException.class, () -> ExtensionNames.binaryName("bad..Main"));
        assertThrows(
            IllegalArgumentException.class,
            () -> new HostDependency("Bad name", false, Set.of())
        );
        assertTrue(ExtensionNames.covers("host.api", "host.api.sub"));
        assertFalse(ExtensionNames.covers("host.api", "host.apix"));
    }

    @Test
    void immutableMetadataIsDefensivelyCopied() {
        var mutable = new ArrayList<>(List.of("Justin"));
        var platforms = new HashSet<>(Set.of("paper"));
        var spec = new ExtensionDescriptor(
            ID,
            "demo.Status",
            VersionRange.any(),
            0,
            platforms,
            Set.of(),
            List.of(),
            List.of(),
            mutable,
            "",
            "",
            ReloadPolicy.HOT_RELOAD
        );
        mutable.clear();
        platforms.clear();
        assertEquals(List.of("Justin"), spec.authors());
        assertEquals(Set.of("paper"), spec.platforms());
        assertThrows(UnsupportedOperationException.class, () -> spec.authors().add("another"));
    }
}
