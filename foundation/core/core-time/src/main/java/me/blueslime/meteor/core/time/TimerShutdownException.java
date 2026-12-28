package me.blueslime.meteor.core.time;

import me.blueslime.meteor.core.api.MeteorException;
import me.blueslime.meteor.core.api.NamespacedKey;

public final class TimerShutdownException extends MeteorException {
    public TimerShutdownException(String message, Throwable cause) {
        super(NamespacedKey.parse("meteor:timer/shutdown"), message, cause);
    }
}
