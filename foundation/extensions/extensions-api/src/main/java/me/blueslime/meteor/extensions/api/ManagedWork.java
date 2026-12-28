package me.blueslime.meteor.extensions.api;

/**
 * Cancellation request, not physical retirement. Scalar observation, no untracked continuations.
 */
public interface ManagedWork extends AutoCloseable {
    enum State {
        WAITING,
        RUNNING,
        CANCELLING,
        SUCCEEDED,
        FAILED,
        CANCELLED
    }

    record Snapshot(
        State state,
        String failure
    ) {
        public boolean terminal() {
            return state == State.SUCCEEDED || state == State.FAILED || state == State.CANCELLED;
        }
    }

    boolean cancel();

    Snapshot snapshot();

    @Override
    default void close() {
        cancel();
    }
}
