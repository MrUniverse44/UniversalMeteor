package me.blueslime.meteor.build.support;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.KeyPairGenerator;
import static org.junit.jupiter.api.Assertions.*;

class ArtifactManifestTest {

    @TempDir
    Path root;

    @Test
    void deterministicStrictInventoryAndSignature() throws Exception {
        Files.createDirectories(root.resolve("repo"));
        Files.writeString(root.resolve("repo/b.pom"), "pom");
        Files.writeString(root.resolve("a.jar"), "data");

        var first = ArtifactManifest.scan(root);
        assertEquals(first, ArtifactManifest.scan(root));
        assertEquals(first, ArtifactManifest.decode(new ByteArrayInputStream(first.encode())));
        first.verify(root);

        var keys = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        byte[] signature = first.sign(keys.getPrivate());
        assertTrue(first.verifySignature(keys.getPublic(), signature));
        Files.writeString(root.resolve("a.jar"), "evil");

        var changed = ArtifactManifest.scan(root);
        assertFalse(changed.verifySignature(keys.getPublic(), signature));
        assertThrows(IOException.class, () -> first.verify(root));
        Files.writeString(root.resolve("a.jar"), "data");
        Files.writeString(root.resolve("extra.jar"), "extra");
        assertThrows(IOException.class, () -> first.verify(root));
    }

    @Test
    void rejectTraversalDuplicateAndMalformedManifest() {
        String h = "meteor-artifact-manifest-v1\n", hash = "0".repeat(64);
        for (String bad : new String[] {
            h + hash + "\t1\t../bad\n",
            h + hash + "\t01\tgood.jar\n",
            h + hash + "\t1\tsame.jar\n" + hash + "\t1\tsame.jar\n",
            h + hash + "\t1\tC:\\fake.jar\n"
        }) {
            assertThrows(
                IOException.class,
                () -> ArtifactManifest.decode(
                    new ByteArrayInputStream(
                        bad.getBytes(StandardCharsets.UTF_8)
                    )
                )
            );
        }
    }
}
