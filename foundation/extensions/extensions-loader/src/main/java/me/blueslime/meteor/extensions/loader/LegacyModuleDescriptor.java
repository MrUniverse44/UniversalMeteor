package me.blueslime.meteor.extensions.loader;

import java.util.List;
import java.util.Objects;

/** Raw v3 metadata. Ids/versions are deliberately not silently normalized into modern SemVer. */
public record LegacyModuleDescriptor(
    String entrypoint,
    boolean annotated,
    String id,
    String name,
    String version,
    List<String> authors,
    String description,
    List<String> dependencies,
    List<String> bukkitDependencies,
    String folderName,
    int priority,
    String platform
) {
    public LegacyModuleDescriptor {
        Objects.requireNonNull(entrypoint);
        if (Objects.requireNonNull(id).isBlank()) {
            throw new IllegalArgumentException("Blank legacy id");
        }
        Objects.requireNonNull(name);
        Objects.requireNonNull(version);
        authors = List.copyOf(authors);
        Objects.requireNonNull(description);
        dependencies = List.copyOf(dependencies);
        bukkitDependencies = List.copyOf(bukkitDependencies);
        Objects.requireNonNull(folderName);
        Objects.requireNonNull(platform);
    }
}
