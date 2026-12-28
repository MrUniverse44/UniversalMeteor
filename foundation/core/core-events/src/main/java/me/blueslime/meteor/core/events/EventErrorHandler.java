package me.blueslime.meteor.core.events;

/** Called on the dispatch thread for a listener exception. Errors remain visible in the report. */
@FunctionalInterface
public interface EventErrorHandler {
    void onError(EventFailure failure) throws Exception;

    static EventErrorHandler reportOnly() {
        return failure -> {};
    }
}
