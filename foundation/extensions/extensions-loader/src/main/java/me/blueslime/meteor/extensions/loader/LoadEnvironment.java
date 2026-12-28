package me.blueslime.meteor.extensions.loader;

import me.blueslime.meteor.core.api.MeteorVersion;
import me.blueslime.meteor.extensions.api.Extension;
import me.blueslime.meteor.extensions.api.ExtensionNames;
import java.util.*;

/** Snapshot of trusted platform visibility. No global lookup across installed plugins. */
public record LoadEnvironment(
    String platform,
    MeteorVersion meteorVersion,
    ClassLoader parent,
    Set<String> sharedParentPackages,
    List<ClassProvider> providers,
    List<String> legacyFallbackHosts
) {
    public LoadEnvironment {
        ExtensionNames.platform(platform);
        Objects.requireNonNull(meteorVersion);
        Objects.requireNonNull(parent);
        sharedParentPackages = ExtensionNames.packages(sharedParentPackages);
        providers = List.copyOf(providers);
        legacyFallbackHosts = List.copyOf(legacyFallbackHosts);
        var keys = new HashSet<String>();
        for (var provider : providers) {
            if (!keys.add(provider.kind() + ":" + provider.id())) {
                throw new IllegalArgumentException("Duplicate provider: " + provider.id());
            }
        }
        if (new HashSet<>(legacyFallbackHosts).size() != legacyFallbackHosts.size()) {
            throw new IllegalArgumentException("Duplicate legacy fallback host");
        }
        legacyFallbackHosts.forEach(ExtensionNames::providerName);
    }

    /** Query an explicitly registered borrowed provider, not every installed plugin/classloader. */
    public Optional<ClassProvider> provider(ClassProvider.Kind kind, String id) {
        Objects.requireNonNull(kind);
        Objects.requireNonNull(id);
        return providers.stream()
            .filter(provider -> provider.kind() == kind && provider.id().equals(id))
            .findFirst();
    }

    /**
     * Build a new visibility snapshot. Already-open extension generations keep their original
     * routes.
     */
    public LoadEnvironment withProvider(ClassProvider provider) {
        var next = new ArrayList<>(providers);
        next.add(Objects.requireNonNull(provider));
        return new LoadEnvironment(
            platform,
            meteorVersion,
            parent,
            sharedParentPackages,
            next,
            legacyFallbackHosts
        );
    }

    /**
     * Future generations no longer route through this provider. Runtime owners still control
     * unloading.
     */
    public LoadEnvironment withoutProvider(ClassProvider.Kind kind, String id) {
        Objects.requireNonNull(kind);
        Objects.requireNonNull(id);
        var next = providers.stream()
            .filter(provider -> provider.kind() != kind || !provider.id().equals(id))
            .toList();
        var fallbacks = kind == ClassProvider.Kind.HOST
            ? legacyFallbackHosts.stream().filter(entry -> !entry.equals(id)).toList()
            : legacyFallbackHosts;
        return new LoadEnvironment(
            platform,
            meteorVersion,
            parent,
            sharedParentPackages,
            next,
            fallbacks
        );
    }

    /** Explicit fallback allowlist together with its declared package exports. */
    public LoadEnvironment withLegacyFallback(String hostId) {
        ExtensionNames.providerName(hostId);
        if (provider(ClassProvider.Kind.HOST, hostId).isEmpty()) {
            throw new IllegalArgumentException("No declared host provider: " + hostId);
        }
        var next = new ArrayList<>(legacyFallbackHosts);
        if (!next.contains(hostId)) {
            next.add(hostId);
        }
        return new LoadEnvironment(
            platform,
            meteorVersion,
            parent,
            sharedParentPackages,
            providers,
            next
        );
    }

    public static LoadEnvironment standalone(MeteorVersion meteorVersion) {
        return new LoadEnvironment(
            "standalone",
            meteorVersion,
            Extension.class.getClassLoader(),
            Set.of(),
            List.of(),
            List.of()
        );
    }
}
