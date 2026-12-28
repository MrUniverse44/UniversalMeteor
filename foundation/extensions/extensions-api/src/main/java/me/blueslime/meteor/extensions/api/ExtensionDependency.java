package me.blueslime.meteor.extensions.api;

import me.blueslime.meteor.core.api.NamespacedKey;
import java.util.Objects;
import java.util.Set;

/** Dependency on another Meteor extension. Imports are package trees explicitly requested. */
public record ExtensionDependency(
    NamespacedKey id,
    VersionRange versions,
    boolean optional,
    Set<String> imports
) {
    public ExtensionDependency {
        Objects.requireNonNull(id);
        Objects.requireNonNull(versions);
        imports = ExtensionNames.packages(imports);
    }
}
