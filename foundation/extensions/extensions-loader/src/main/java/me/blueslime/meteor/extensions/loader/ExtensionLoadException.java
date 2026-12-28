package me.blueslime.meteor.extensions.loader;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.extensions.api.ExtensionException;

public final class ExtensionLoadException extends ExtensionException {
    public enum Reason {
        INVALID_ARTIFACT,
        MISSING_DEPENDENCY,
        INCOMPATIBLE_DEPENDENCY,
        ROUTE_CONFLICT,
        LINKAGE,
        CLOSED
    }

    private final Reason reason;

    public ExtensionLoadException(Reason reason, String message, Throwable cause) {
        super(
            NamespacedKey.of(
                "meteor",
                "extension/" + reason.name().toLowerCase(java.util.Locale.ROOT)
            ),
            message,
            cause
        );
        this.reason = reason;
    }

    public ExtensionLoadException(Reason reason, String message) {
        this(reason, message, null);
    }

    public Reason reason() {
        return reason;
    }
}
