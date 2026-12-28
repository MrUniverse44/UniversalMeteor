package me.blueslime.meteor.core.time;

import me.blueslime.meteor.core.api.NamespacedKey;
import java.util.Objects;

/**
 * Immutable observation of a timer. Accepted executions includes queued work. A failure is the
 * original execution/submission/arming failure, including cancellation failures.
 */
public record TimerSnapshot(
    long id,
    NamespacedKey owner,
    TimerState state,
    long acceptedExecutions,
    long successfulExecutions,
    long skippedTicks,
    Throwable failure
) {
    public TimerSnapshot {
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(state, "state");
    }

    public boolean terminal() {
        return state.terminal();
    }
}
