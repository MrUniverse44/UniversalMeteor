package me.blueslime.meteor.platforms.api.scheduler;

/**
 * May check cancellation cooperatively. Native game threads must never be interrupted by Meteor.
 */
@FunctionalInterface
public interface ScheduledWork<T> {
    T run(Cancellation cancellation) throws Exception;

    @FunctionalInterface
    interface Cancellation {
        boolean requested();

        default void checkpoint() {
            if (requested()) {
                throw new java.util.concurrent.CancellationException("Platform task cancelled");
            }
        }
    }
}
