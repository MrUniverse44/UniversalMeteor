package me.blueslime.meteor.core.concurrency;

import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletionException;

/** An immutable terminal outcome. Cancellation is terminal only after user work has exited. */
public sealed interface TaskResult<T>
    permits TaskResult.Success, TaskResult.Failure, TaskResult.Cancelled {
    record Success<T>(
        T value
    ) implements TaskResult<T> {}

    record Failure<T>(
        Throwable cause
    ) implements TaskResult<T> {
        public Failure {
            Objects.requireNonNull(cause, "cause");
        }
    }

    /** cause may be null. Otherwise preserves the throwable produced while cancelling. */
    record Cancelled<T>(
        CancellationReason reason,
        Throwable cause
    ) implements TaskResult<T> {
        public Cancelled {
            Objects.requireNonNull(reason, "reason");
        }
    }

    default T orThrow() {
        return switch (this) {
        case Success<T>(var value) -> value;
        case Failure<T>(var cause) -> throw new CompletionException(cause);
        case Cancelled<T>(var reason, var cause) -> {
            var exception = new CancellationException("Meteor task cancelled: " + reason);
            if (cause != null) {
                exception.initCause(cause);
            }
            throw exception;
        }
        };
    }
}
