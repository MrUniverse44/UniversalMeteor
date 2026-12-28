package me.blueslime.meteor.actions.api;

import java.util.*;
import java.util.concurrent.CompletionStage;

public interface ActionExecution {
    enum State {
        COMPLETED,
        STOPPED,
        CANCELLED,
        FAILED,
        REJECTED
    }

    record Outcome(
        State state,
        int executed,
        int skipped,
        Optional<Throwable> failure
    ) {
        public Outcome {
            Objects.requireNonNull(state);
            Objects.requireNonNull(failure);
            if (executed < 0 || skipped < 0) {
                throw new IllegalArgumentException("count");
            }
        }
    }

    /** Orchestration outcome, not proof of physical retirement of every asynchronous effect. */
    CompletionStage<Outcome> result();

    boolean cancel();
}
