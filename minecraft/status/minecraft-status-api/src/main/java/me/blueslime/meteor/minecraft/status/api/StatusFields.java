package me.blueslime.meteor.minecraft.status.api;

import java.util.Objects;

/** Explicit patch semantics. Default reproduces existing adapter-specific behavior. */
public record StatusFields(
    boolean description,
    boolean versionName,
    boolean protocol,
    OptionalField players,
    OptionalField icon
) {
    public enum OptionalField {
        /** Apply a supplied value, otherwise use the adapter's advertised absent-field behavior. */
        DEFAULT,
        /** Leave native field untouched. No replacement value may be supplied. */
        PRESERVE,
        /** Hide/remove native field where supported. No replacement value may be supplied. */
        REMOVE
    }

    public StatusFields {
        Objects.requireNonNull(players);
        Objects.requireNonNull(icon);
    }

    public static final StatusFields DEFAULT = new StatusFields(
        true,
        true,
        true,
        OptionalField.DEFAULT,
        OptionalField.DEFAULT
    );
    public static final StatusFields PRESERVE = new StatusFields(
        false,
        false,
        false,
        OptionalField.PRESERVE,
        OptionalField.PRESERVE
    );

    public void validate(StatusCapabilities capabilities) {
        if (players == OptionalField.REMOVE
            && capabilities.missingPlayers() != StatusCapabilities.MissingFieldPolicy.HIDE_OR_REMOVE) {
            throw new IllegalArgumentException("Adapter cannot explicitly hide/remove players");
        }
        if (icon == OptionalField.REMOVE
            && capabilities.missingIcon() != StatusCapabilities.MissingFieldPolicy.HIDE_OR_REMOVE) {
            throw new IllegalArgumentException("Adapter cannot explicitly remove icon");
        }
    }
}
