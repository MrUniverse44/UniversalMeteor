package me.blueslime.meteor.extensions.loader;

import me.blueslime.meteor.core.api.MeteorVersion;
import java.util.Set;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LoadEnvironmentTest {
    @Test
    void explicitProviderSnapshotsAndFallbacks() {
        var initial = LoadEnvironment.standalone(MeteorVersion.of(4, 0, 0));
        var provider = ClassProvider.host("Vault", getClass().getClassLoader(), Set.of("vault.api"));
        assertThrows(IllegalArgumentException.class, () -> initial.withLegacyFallback("Vault"));
        var next = initial.withProvider(provider).withLegacyFallback("Vault");
        assertTrue(initial.provider(ClassProvider.Kind.HOST, "Vault").isEmpty());
        assertEquals(provider, next.provider(ClassProvider.Kind.HOST, "Vault").orElseThrow());
        assertTrue(provider.exposesPackage("vault.api.sub"));
        assertFalse(provider.exposesPackage("vault.internal"));
        assertThrows(IllegalArgumentException.class, () -> next.withProvider(provider));
        var removed = next.withoutProvider(ClassProvider.Kind.HOST, "Vault");
        assertTrue(removed.legacyFallbackHosts().isEmpty());
        assertTrue(removed.providers().isEmpty());
        assertEquals(java.util.List.of("Vault"), next.legacyFallbackHosts());
    }
}
