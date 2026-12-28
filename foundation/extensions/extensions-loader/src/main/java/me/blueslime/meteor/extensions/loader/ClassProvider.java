package me.blueslime.meteor.extensions.loader;

import me.blueslime.meteor.core.api.MeteorVersion;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.extensions.api.ExtensionNames;
import java.util.Objects;
import java.util.Set;

/** Borrowed loader and exported package trees, supplied by a trusted host/runtime adapter. */
public record ClassProvider(
    Kind kind,
    String id,
    MeteorVersion version,
    ClassLoader loader,
    Set<String> exports
) {
    public enum Kind {
        PLATFORM,
        HOST,
        EXTENSION
    }

    public ClassProvider {
        Objects.requireNonNull(kind);
        Objects.requireNonNull(loader);
        exports = ExtensionNames.packages(exports);
        if (kind == Kind.EXTENSION) {
            NamespacedKey.parse(id);
            Objects.requireNonNull(version);
        } else {
            ExtensionNames.providerName(id);
            if (version != null) {
                throw new IllegalArgumentException("Native versions are host-specific");
            }
        }
    }

    public static ClassProvider platform(String id, ClassLoader loader, Set<String> exports) {
        return new ClassProvider(Kind.PLATFORM, id, null, loader, exports);
    }

    public static ClassProvider host(String id, ClassLoader loader, Set<String> exports) {
        return new ClassProvider(Kind.HOST, id, null, loader, exports);
    }

    public static ClassProvider extension(
        NamespacedKey id,
        MeteorVersion version,
        ClassLoader loader,
        Set<String> exports
    ) {
        return new ClassProvider(Kind.EXTENSION, id.toString(), version, loader, exports);
    }

    /** Package tree declared visible through this provider. Does not load or initialize a class. */
    public boolean exposesPackage(String prefix) {
        return exposes(ExtensionNames.packageName(prefix));
    }

    boolean exposes(String prefix) {
        return exports.stream().anyMatch(p -> ExtensionNames.covers(p, prefix));
    }
}
