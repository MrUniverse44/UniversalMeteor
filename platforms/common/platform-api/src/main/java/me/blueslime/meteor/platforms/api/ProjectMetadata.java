package me.blueslime.meteor.platforms.api;

import me.blueslime.meteor.core.api.MeteorIdentity;
import java.util.List;
import java.util.Objects;

/** Detached metadata for an application/feature, independent of native plugin descriptors. */
public record ProjectMetadata(
    MeteorIdentity identity,
    String description,
    List<String> authors
) {
    public ProjectMetadata {
        Objects.requireNonNull(identity);
        Objects.requireNonNull(description);
        authors = List.copyOf(authors);
        if (authors.stream().anyMatch(String::isBlank)) {
            throw new IllegalArgumentException("Blank author");
        }
    }

    public static ProjectMetadata named(String id, String version, String name) {
        var identity = MeteorIdentity.of(id, version);
        return new ProjectMetadata(
            new MeteorIdentity(identity.id(), identity.version(), name),
            "",
            List.of()
        );
    }
}
