package me.blueslime.meteor.extensions.api;

import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/** Shared naming validation for descriptors, generation plans and loader routes. */
public final class ExtensionNames {
    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z_$][A-Za-z0-9_$]*");
    private static final Pattern PROVIDER = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]*");
    private static final Pattern PLATFORM = Pattern.compile("[a-z0-9][a-z0-9._-]*");
    private static final Pattern DIRECTORY = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]*");

    private ExtensionNames() {}

    public static String binaryName(String value) {
        Objects.requireNonNull(value, "binary name");
        for (String part : value.split("\\.", -1)) {
            if (!IDENTIFIER.matcher(part).matches()) {
                throw new IllegalArgumentException("Invalid binary name: " + value);
            }
        }
        return value;
    }

    public static String packageName(String value) {
        return binaryName(value);
    }

    public static Set<String> packages(Set<String> values) {
        var copy = Set.copyOf(values);
        copy.forEach(ExtensionNames::packageName);
        return copy;
    }

    public static boolean covers(String prefix, String packageName) {
        return packageName.equals(prefix) || packageName.startsWith(prefix + ".");
    }

    public static String providerName(String value) {
        if (!PROVIDER.matcher(Objects.requireNonNull(value)).matches()) {
            throw new IllegalArgumentException("Invalid host provider: " + value);
        }
        return value;
    }

    public static String platform(String value) {
        if (!PLATFORM.matcher(Objects.requireNonNull(value)).matches()) {
            throw new IllegalArgumentException("Invalid platform: " + value);
        }
        return value;
    }

    /** Empty means the runtime derives a stable path from the extension id. No arbitrary paths. */
    public static String dataDirectory(String value) {
        Objects.requireNonNull(value);
        if (value.isEmpty()) {
            return value;
        }
        String stem = value.split("\\.", 2)[0].toUpperCase(java.util.Locale.ROOT);
        if (!DIRECTORY.matcher(value).matches()
            || value.endsWith(".")
            || stem.matches("CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9]")) {
            throw new IllegalArgumentException("Invalid portable data directory: " + value);
        }
        return value;
    }
}
