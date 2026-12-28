package me.blueslime.meteor.extensions.api;

import me.blueslime.meteor.core.api.MeteorIdentity;
import me.blueslime.meteor.core.api.NamespacedKey;
import java.util.*;

/** Immutable, classloader-neutral metadata for one modern entrypoint. */
public record ExtensionDescriptor(
    MeteorIdentity identity,
    String entrypoint,
    VersionRange meteorVersions,
    int priority,
    Set<String> platforms,
    Set<String> exports,
    List<ExtensionDependency> dependencies,
    List<HostDependency> hostDependencies,
    List<String> authors,
    String description,
    String dataDirectory,
    ReloadPolicy reloadPolicy
) {
    public ExtensionDescriptor {
        Objects.requireNonNull(identity);
        ExtensionNames.binaryName(entrypoint);
        Objects.requireNonNull(meteorVersions);
        platforms = Set.copyOf(platforms);
        platforms.forEach(ExtensionNames::platform);
        exports = ExtensionNames.packages(exports);
        dependencies = List.copyOf(dependencies);
        hostDependencies = List.copyOf(hostDependencies);
        authors = List.copyOf(authors);
        authors.forEach(
            a -> {
                if (a.isBlank()) {
                    throw new IllegalArgumentException("Blank author");
                }
            }
        );
        Objects.requireNonNull(description);
        ExtensionNames.dataDirectory(dataDirectory);
        Objects.requireNonNull(reloadPolicy);
        var moduleIds = new HashSet<NamespacedKey>();
        for (var dependency : dependencies) {
            if (identity.id().equals(dependency.id()) || !moduleIds.add(dependency.id())) {
                throw new IllegalArgumentException(
                    "Self or duplicate extension dependency: " + dependency.id()
                );
            }
        }
        var hostIds = new HashSet<String>();
        for (var dependency : hostDependencies) {
            if (!hostIds.add(dependency.name())) {
                throw new IllegalArgumentException(
                    "Duplicate host dependency: " + dependency.name()
                );
            }
        }
    }

    public NamespacedKey id() {
        return identity.id();
    }

    public boolean supports(String platform) {
        ExtensionNames.platform(platform);
        return platforms.isEmpty() || platforms.contains(platform);
    }

    public static ExtensionDescriptor simple(MeteorIdentity identity, String entrypoint) {
        return new ExtensionDescriptor(
            identity,
            entrypoint,
            VersionRange.any(),
            0,
            Set.of(),
            Set.of(),
            List.of(),
            List.of(),
            List.of(),
            "",
            "",
            ReloadPolicy.RESTART_REQUIRED
        );
    }
}
