package me.blueslime.meteor.extensions.loader;

import me.blueslime.meteor.extensions.api.ExtensionDescriptor;
import java.util.List;
import java.util.Set;

/** Scalar metadata only. Effective classes reflect the Java runtime's multi-release view. */
public record JarInspection(
    List<ExtensionDescriptor> extensions,
    List<LegacyModuleDescriptor> legacy,
    Set<String> effectiveClasses,
    Set<String> archiveClasses
) {
    public JarInspection {
        extensions = List.copyOf(extensions);
        legacy = List.copyOf(legacy);
        effectiveClasses = Set.copyOf(effectiveClasses);
        archiveClasses = Set.copyOf(archiveClasses);
    }

    public boolean isLegacy() {
        return !legacy.isEmpty();
    }
}
