package me.blueslime.meteor.extensions.api;

import java.util.Set;

/**
 * Native host/plugin dependency. Its name is case-sensitive. Native version syntax is
 * host-specific.
 */
public record HostDependency(
    String name,
    boolean optional,
    Set<String> imports
) {
    public HostDependency {
        ExtensionNames.providerName(name);
        imports = ExtensionNames.packages(imports);
    }
}
