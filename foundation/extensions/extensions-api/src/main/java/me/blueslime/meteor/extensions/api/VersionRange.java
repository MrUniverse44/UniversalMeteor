package me.blueslime.meteor.extensions.api;

import me.blueslime.meteor.core.api.MeteorVersion;
import java.util.Objects;

/** Explicit semantic-version precedence range. Build metadata does not affect matching. */
public record VersionRange(
    MeteorVersion minimum,
    boolean includeMinimum,
    MeteorVersion maximum,
    boolean includeMaximum
) {
    public VersionRange {
        if (minimum == null && includeMinimum || maximum == null && includeMaximum) {
            throw new IllegalArgumentException("Unbounded endpoints cannot be inclusive");
        }
        if (minimum != null && maximum != null) {
            int order = minimum.comparePrecedenceTo(maximum);
            if (order > 0 || order == 0 && !(includeMinimum && includeMaximum)) {
                throw new IllegalArgumentException("Empty version range");
            }
        }
    }

    public static VersionRange any() {
        return new VersionRange(null, false, null, false);
    }

    public static VersionRange exact(MeteorVersion version) {
        Objects.requireNonNull(version);
        return new VersionRange(version, true, version, true);
    }

    public static VersionRange between(MeteorVersion minimum, MeteorVersion maximum) {
        return new VersionRange(
            Objects.requireNonNull(minimum),
            true,
            Objects.requireNonNull(maximum),
            false
        );
    }

    /** Syntax: *, exact SemVer, or intervals e.g. [1.0.0,2.0.0), (,2.0.0], [1.0.0,). */
    public static VersionRange parse(String text) {
        Objects.requireNonNull(text);
        if (text.equals("*")) {
            return any();
        }
        if (!(text.startsWith("[") || text.startsWith("("))) {
            return exact(MeteorVersion.parse(text));
        }
        if (!(text.endsWith("]") || text.endsWith(")"))) {
            throw new IllegalArgumentException("Invalid range: " + text);
        }
        String[] endpoints = text.substring(1, text.length() - 1).split(",", -1);
        if (endpoints.length != 2) {
            throw new IllegalArgumentException("Invalid range: " + text);
        }
        return new VersionRange(
            endpoints[0].isEmpty() ? null : MeteorVersion.parse(endpoints[0]),
            text.startsWith("["),
            endpoints[1].isEmpty() ? null : MeteorVersion.parse(endpoints[1]),
            text.endsWith("]")
        );
    }

    public boolean contains(MeteorVersion version) {
        Objects.requireNonNull(version);
        if (minimum != null) {
            int order = version.comparePrecedenceTo(minimum);
            if (order < 0 || order == 0 && !includeMinimum) {
                return false;
            }
        }
        if (maximum != null) {
            int order = version.comparePrecedenceTo(maximum);
            if (order > 0 || order == 0 && !includeMaximum) {
                return false;
            }
        }
        return true;
    }

    @Override
    public String toString() {
        if (minimum == null && maximum == null) {
            return "*";
        }
        if (includeMinimum && includeMaximum && minimum.equals(maximum)) {
            return minimum.toString();
        }
        return (includeMinimum ? "[" : "(")
            + (minimum == null ? "" : minimum)
            + ","
            + (maximum == null ? "" : maximum)
            + (includeMaximum ? "]" : ")");
    }
}
