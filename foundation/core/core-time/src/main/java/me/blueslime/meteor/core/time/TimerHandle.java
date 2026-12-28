package me.blueslime.meteor.core.time;

/** A registration handle, independent of the executor's individual iteration handles. */
public interface TimerHandle extends AutoCloseable {
    TimerSnapshot snapshot();

    /** Cancel future iterations and request cancellation of active work, without joining it. */
    boolean cancel();

    @Override
    default void close() {
        cancel();
    }
}
