package me.blueslime.meteor.extensions.api;

import me.blueslime.meteor.container.api.ServiceKey;
import me.blueslime.meteor.container.api.ServiceResolver;

import me.blueslime.meteor.core.concurrency.TaskBody;
import me.blueslime.meteor.core.api.QuiescentScope;
import java.util.concurrent.Callable;
import me.blueslime.meteor.core.events.Event;
import me.blueslime.meteor.core.events.EventPriority;
import me.blueslime.meteor.core.events.EventListener;
import me.blueslime.meteor.core.events.Subscription;
import me.blueslime.meteor.core.time.RepeatMode;
import java.time.Duration;
import java.util.Optional;

/**
 * Activation-scoped capabilities. Retain this instead of the callback-only lifecycle context.
 * Invoke only from lifecycle hooks or managed callbacks. Work/timers require active admission.
 * subscriptions may be registered during start, but cannot invoke code before activation.
 */
public interface ExtensionSession extends ServiceResolver {
    ActivationId activation();

    @Override
    <T> Optional<T> find(Class<T> type);

    /** Compatibility for simple external contexts. The managed runtime overrides named lookup. */
    @Override
    default <T> Optional<T> find(ServiceKey<T> key) {
        return key.named() ? Optional.empty() : find(key.type());
    }

    default <E extends Event> Subscription subscribe(
        Class<E> type,
        EventListener<? super E> listener
    ) {
        return subscribe(type, EventPriority.NORMAL, false, listener);
    }

    <E extends Event> Subscription subscribe(
        Class<E> type,
        EventPriority priority,
        boolean receiveCancelled,
        EventListener<? super E> listener
    );

    ManagedWork execute(TaskBody<Void> body);

    default ManagedWork execute(Runnable body) {
        return execute(
            token -> {
                body.run();
                return null;
            }
        );
    }

    ManagedWork schedule(Duration delay, TaskBody<Void> body);

    ManagedWork repeat(
        Duration initialDelay,
        Duration interval,
        RepeatMode mode,
        TaskBody<Void> body
    );

    void publish(Event event);

    /** Transfer trusted adapter work ownership during an active managed callback. */
    default <S extends QuiescentScope> S adoptScope(S scope) {
        throw new UnsupportedOperationException("Managed extension runtime required");
    }

    /**
     * Execute a callback from an adopted adapter scope with the generation gate and classloader
     * context. A sealed generation rejects entry.
     */
    default <T> T invokeManaged(Callable<T> callback) throws Exception {
        throw new UnsupportedOperationException("Managed extension runtime required");
    }
}
