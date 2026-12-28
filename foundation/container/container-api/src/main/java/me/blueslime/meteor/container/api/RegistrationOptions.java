package me.blueslime.meteor.container.api;

import java.util.Objects;

/**
 * Ownership is compared by reference identity, not equals(). Persistent bindings survive owner
 * removal, not an explicit unregister or container shutdown. This registry does not own the
 * lifecycle of the stored object.
 */
public record RegistrationOptions(
    Object owner,
    boolean persistent
) {
    public static final RegistrationOptions DEFAULT = new RegistrationOptions(null, false);

    public static RegistrationOptions ownedBy(Object owner) {
        return new RegistrationOptions(Objects.requireNonNull(owner, "owner"), false);
    }

    public static RegistrationOptions persistent(Object owner) {
        return new RegistrationOptions(owner, true);
    }
}
