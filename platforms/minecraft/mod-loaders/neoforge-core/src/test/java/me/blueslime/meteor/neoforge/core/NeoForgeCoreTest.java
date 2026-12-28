package me.blueslime.meteor.neoforge.core;

import net.neoforged.neoforgespi.language.IModInfo;
import org.apache.maven.artifact.versioning.DefaultArtifactVersion;
import org.junit.jupiter.api.Test;
import java.lang.reflect.Proxy;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class NeoForgeCoreTest {
    private static IModInfo mod(String id, String version) {
        return (IModInfo) Proxy.newProxyInstance(
            IModInfo.class.getClassLoader(),
            new Class<?>[] { IModInfo.class },
            (proxy, method, args) -> switch (method.getName()) {
            case "getModId", "getDisplayName" -> id;
            case "getVersion" -> new DefaultArtifactVersion(version);
            default -> throw new AssertionError(method.getName());
            }
        );
    }

    @Test
    void nativeMetadataIsDetachedAndSorted() {
        var source = new ArrayList<>(List.of(mod("z", "1.2"), mod("a", "2.3")));
        var snapshot = NeoForgeCore.captureMetadata(source);
        source.clear();
        assertEquals(List.of("a", "z"), List.copyOf(snapshot.entries().keySet()));
        assertEquals("2.3", snapshot.find("a").orElseThrow().version());
        assertThrows(UnsupportedOperationException.class, () -> snapshot.entries().clear());
        assertTrue(snapshot.find("missing").isEmpty());
    }

    @Test
    void duplicateNativeIdentifiersRejected() {
        assertThrows(
            IllegalStateException.class,
            () -> NeoForgeCore.captureMetadata(List.of(mod("a", "1"), mod("a", "2")))
        );
    }
}
