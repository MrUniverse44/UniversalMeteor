package me.blueslime.meteor.core.lifecycle;

import me.blueslime.meteor.core.api.MeteorException;
import me.blueslime.meteor.core.api.NamespacedKey;
import java.time.Duration;

/** Budget exceeded. It does not mean the underlying callback has been forcibly stopped. */
public final class LifecycleTimeoutException extends MeteorException {
    private final Duration budget;

    LifecycleTimeoutException(String operation, Duration budget) {
        super(
            NamespacedKey.of("meteor", "lifecycle/timeout"),
            operation + " exceeded budget " + budget
        );
        this.budget = budget;
    }

    public Duration budget() {
        return budget;
    }
}
