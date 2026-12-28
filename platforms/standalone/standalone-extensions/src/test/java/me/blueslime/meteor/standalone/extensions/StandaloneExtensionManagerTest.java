package me.blueslime.meteor.standalone.extensions;

import me.blueslime.meteor.core.api.*;
import me.blueslime.meteor.extensions.runtime.OperationReport;
import me.blueslime.meteor.standalone.core.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class StandaloneExtensionManagerTest {
    @TempDir
    Path root;
    static final MeteorIdentity ID = MeteorIdentity.of("test:extensions", "1.0.0");

    @Test
    void noAutomaticJarActivationAndRelativePathsValidated() throws Exception {
        var inputs = Files.createDirectory(root.resolve("extensions"));
        Files.writeString(inputs.resolve("unknown.jar"), "not a jar");
        try (var host = StandaloneHost.builder(ID, root).feature(StandaloneExtensions.feature()).build()) {
            host.start();
            var extensions = host.services().require(StandaloneExtensionManager.class);
            assertTrue(extensions.snapshots().isEmpty());
            assertThrows(
                java.io.IOException.class,
                () -> extensions.install(
                    NamespacedKey.parse("test:bad"),
                    Path.of("../outside.jar")
                )
            );
            assertThrows(
                java.io.IOException.class,
                () -> extensions.install(
                    NamespacedKey.parse("test:bad"),
                    root.resolve("extensions/unknown.jar")
                )
            );
            assertThrows(
                java.io.IOException.class,
                () -> extensions.install(
                    NamespacedKey.parse("test:bad"),
                    Path.of("missing.jar")
                )
            );
            assertFalse(
                extensions
                    .install(NamespacedKey.parse("test:bad"), Path.of("unknown.jar"))
                    .successful()
            );
            assertTrue(Files.isRegularFile(inputs.resolve("unknown.jar")));
        }
        assertTrue(Files.isRegularFile(inputs.resolve("unknown.jar")));
    }

    @Test
    void initialInvalidManifestFailsHostWithoutDeletingInput() throws Exception {
        var inputs = Files.createDirectory(root.resolve("extensions"));
        Files.writeString(inputs.resolve("invalid.jar"), "not a jar");
        var feature = StandaloneExtensions.feature(
            StandaloneExtensions.Options.defaults()
                .withInitial(
                    Map.of(
                        NamespacedKey.parse("test:invalid"),
                        Path.of("invalid.jar")
                    )
                )
        );
        var host = StandaloneHost.builder(ID, root).feature(feature).build();
        assertThrows(StandaloneStartupException.class, host::start);
        assertTrue(Files.isRegularFile(inputs.resolve("invalid.jar")));
        try (var next = StandaloneHost.builder(ID, root).feature(StandaloneExtensions.feature()).build()) {
            next.start();
        }
    }
}
