package me.blueslime.meteor.minecraft.status.api;

import java.util.Objects;
import java.util.Set;

/**
 * Detached, explicit adapter capabilities. Optional-field policy describes absent snapshot fields:
 * PRESERVE_NATIVE means the adapter cannot promise removal, HIDE/REMOVE means it intentionally
 * clears.
 */
public record StatusCapabilities(
    Set<Field> writable,
    Set<RequestField> requestFields,
    MissingFieldPolicy missingPlayers,
    MissingFieldPolicy missingIcon,
    boolean reported
) {
    public enum Field {
        DESCRIPTION,
        VERSION_NAME,
        VERSION_PROTOCOL,
        ONLINE,
        MAX,
        SAMPLE,
        ICON
    }

    public enum RequestField {
        HOST,
        PROTOCOL,
        LOCALE
    }

    public enum MissingFieldPolicy {
        PRESERVE_NATIVE,
        HIDE_OR_REMOVE,
        UNSPECIFIED
    }

    public StatusCapabilities {
        writable = Set.copyOf(writable);
        requestFields = Set.copyOf(requestFields);
        Objects.requireNonNull(missingPlayers);
        Objects.requireNonNull(missingIcon);
    }

    public static StatusCapabilities unreported() {
        return new StatusCapabilities(
            Set.of(),
            Set.of(),
            MissingFieldPolicy.UNSPECIFIED,
            MissingFieldPolicy.UNSPECIFIED,
            false
        );
    }

    public boolean canWrite(Field field) {
        return writable.contains(field);
    }

    public boolean canMatch(RequestField field) {
        return requestFields.contains(field);
    }
}
