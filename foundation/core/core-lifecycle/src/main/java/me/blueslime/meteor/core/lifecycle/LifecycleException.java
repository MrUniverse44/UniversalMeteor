package me.blueslime.meteor.core.lifecycle;

import me.blueslime.meteor.core.api.MeteorException;
import me.blueslime.meteor.core.api.NamespacedKey;
import java.util.List;

/** Aggregate of a failed activation or deactivation, in occurrence order. */
public final class LifecycleException extends MeteorException {
    private final List<LifecycleFailure> failures;

    LifecycleException(List<LifecycleFailure> failures) {
        this(List.copyOf(failures), failures.getFirst());
    }

    private LifecycleException(List<LifecycleFailure> failures, LifecycleFailure primary) {
        super(
            NamespacedKey.of("meteor", "lifecycle/failure"),
            primary.component()
                + " "
                + primary.operation()
                + " failed ("
                + failures.size()
                + " failure(s); see failures())",
            primary.cause()
        );
        this.failures = failures;
        for (int i = 1; i < failures.size(); i++) {
            addSuppressed(failures.get(i).cause());
        }
    }

    public List<LifecycleFailure> failures() {
        return failures;
    }
}
