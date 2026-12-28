package me.blueslime.meteor.extensions.api;

import me.blueslime.meteor.core.api.MeteorException;
import me.blueslime.meteor.core.api.NamespacedKey;

/** Failure with machine-readable code. Do not retain raw module exceptions indefinitely. */
public class ExtensionException extends MeteorException {
    public ExtensionException(NamespacedKey code, String message, Throwable cause) {
        super(code, message, cause);
    }
}
