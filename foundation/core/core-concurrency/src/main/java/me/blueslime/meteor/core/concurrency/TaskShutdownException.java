package me.blueslime.meteor.core.concurrency;

import me.blueslime.meteor.core.api.MeteorException;
import me.blueslime.meteor.core.api.NamespacedKey;

/** A shutdown wait timed out or was interrupted. Uncooperative tasks are never killed. */
public final class TaskShutdownException extends MeteorException {
    public TaskShutdownException(String message, Throwable cause) {
        super(NamespacedKey.of("meteor", "concurrency/shutdown"), message, cause);
    }
}
