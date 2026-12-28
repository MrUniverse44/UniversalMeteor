package me.blueslime.meteor.core.api;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Semantic version with bounded (nonnegative Java int) major/minor/patch. Record equality includes
 * build metadata. Precedence deliberately ignores it. Use comparePrecedenceTo for version
 * selection, not string comparison.
 */
public record MeteorVersion(
    int major,
    int minor,
    int patch,
    List<String> preRelease,
    List<String> buildMetadata
) {
    private static final Pattern IDENTIFIER = Pattern.compile("[0-9A-Za-z-]+");

    public MeteorVersion {
        if (major < 0 || minor < 0 || patch < 0) {
            throw new IllegalArgumentException("Version components must be nonnegative");
        }
        preRelease = validateIdentifiers(preRelease, true);
        buildMetadata = validateIdentifiers(buildMetadata, false);
    }

    public static MeteorVersion of(int major, int minor, int patch) {
        return new MeteorVersion(major, minor, patch, List.of(), List.of());
    }

    public static MeteorVersion parse(String text) {
        Objects.requireNonNull(text, "text");
        int plus = text.indexOf('+');
        String main = plus < 0 ? text : text.substring(0, plus);
        String metadata = plus < 0 ? null : text.substring(plus + 1);
        int dash = main.indexOf('-');
        String core = dash < 0 ? main : main.substring(0, dash);
        String prerelease = dash < 0 ? null : main.substring(dash + 1);
        String[] components = core.split("\\.", -1);
        if (components.length != 3) {
            throw new IllegalArgumentException("Invalid semantic version: " + text);
        }
        for (String component : components) {
            if (!numeric(component) || component.length() > 1 && component.charAt(0) == '0') {
                throw new IllegalArgumentException("Invalid semantic version: " + text);
            }
        }
        try {
            return new MeteorVersion(
                Integer.parseInt(components[0]),
                Integer.parseInt(components[1]),
                Integer.parseInt(components[2]),
                identifiers(prerelease),
                identifiers(metadata)
            );
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("Version component exceeds int range: " + text, ex);
        }
    }

    public boolean isPreRelease() {
        return !preRelease.isEmpty();
    }

    public boolean isAtLeast(MeteorVersion minimum) {
        return comparePrecedenceTo(minimum) >= 0;
    }

    public int comparePrecedenceTo(MeteorVersion other) {
        Objects.requireNonNull(other, "other");
        int result = Integer.compare(major, other.major);
        if (result == 0) {
            result = Integer.compare(minor, other.minor);
        }
        if (result == 0) {
            result = Integer.compare(patch, other.patch);
        }
        if (result != 0) {
            return result;
        }
        if (preRelease.isEmpty() || other.preRelease.isEmpty()) {
            return Boolean.compare(preRelease.isEmpty(), other.preRelease.isEmpty());
        }
        for (int i = 0; i < Math.min(preRelease.size(), other.preRelease.size()); i++) {
            result = compareIdentifier(preRelease.get(i), other.preRelease.get(i));
            if (result != 0) {
                return result;
            }
        }
        return Integer.compare(preRelease.size(), other.preRelease.size());
    }

    private static int compareIdentifier(String left, String right) {
        boolean ln = numeric(left), rn = numeric(right);
        if (ln && rn) {
            // Numeric prerelease identifiers have no leading zeros and may exceed long.
            int lengthOrder = Integer.compare(left.length(), right.length());
            return lengthOrder == 0 ? left.compareTo(right) : lengthOrder;
        }
        if (ln != rn) {
            return ln ? -1 : 1;
        }
        return left.compareTo(right);
    }

    private static boolean numeric(String value) {
        return !value.isEmpty() && value.chars().allMatch(c -> c >= '0' && c <= '9');
    }

    private static List<String> identifiers(String value) {
        return value == null ? List.of() : Arrays.asList(value.split("\\.", -1));
    }

    private static List<String> validateIdentifiers(List<String> identifiers, boolean prerelease) {
        var copy = List.copyOf(identifiers);
        for (String id : copy) {
            if (!IDENTIFIER.matcher(id).matches()
                || prerelease && numeric(id) && id.length() > 1 && id.charAt(0) == '0') {
                throw new IllegalArgumentException("Invalid version identifier: " + id);
            }
        }
        return copy;
    }

    @Override
    public String toString() {
        return major
            + "."
            + minor
            + "."
            + patch
            + (preRelease.isEmpty() ? "" : "-" + String.join(".", preRelease))
            + (buildMetadata.isEmpty() ? "" : "+" + String.join(".", buildMetadata));
    }
}
