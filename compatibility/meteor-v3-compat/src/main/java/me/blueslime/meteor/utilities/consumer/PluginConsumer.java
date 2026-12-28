package me.blueslime.meteor.utilities.consumer;

import java.util.Objects;
import java.util.function.Consumer;

/**
 * Legacy checked callback helper. Does not allocate executors, swallow Errors or dispatch native
 * work.
 */
@Deprecated
@FunctionalInterface
public interface PluginConsumer<T> {
    T executeConsumer() throws Exception;

    @FunctionalInterface
    interface PluginOutConsumer {
        void executeConsumer() throws Exception;
    }

    @FunctionalInterface
    interface PluginExecutableConsumer<T> {
        T accept();
    }

    @FunctionalInterface
    interface ReturnablePluginConsumer<V, K> {
        V accept(K arg);
    }

    static <V, K> ReturnablePluginConsumer<V, K> ofReturnable(ReturnablePluginConsumer<V, K> c) {
        return Objects.requireNonNull(c);
    }

    static <T> PluginConsumer<T> of(PluginConsumer<T> c) {
        return Objects.requireNonNull(c);
    }

    static void process(PluginOutConsumer c) {
        process(c, Exception::printStackTrace);
    }

    static void process(String message, PluginOutConsumer c) {
        process(c);
    }

    static void process(PluginOutConsumer c, Consumer<Exception> error) {
        try {
            c.executeConsumer();
        } catch (Exception e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            error.accept(e);
        }
    }

    static <T> T ofUnchecked(PluginConsumer<T> c) {
        return ofUnchecked(c, Exception::printStackTrace, () -> null);
    }

    static <T> T ofUnchecked(PluginConsumer<T> c, Consumer<Exception> error) {
        return ofUnchecked(c, error, () -> null);
    }

    static <T> T ofUnchecked(PluginConsumer<T> c, PluginExecutableConsumer<T> fallback) {
        return ofUnchecked(c, Exception::printStackTrace, fallback);
    }

    static <T> T ofUnchecked(
        PluginConsumer<T> c,
        Consumer<Exception> error,
        PluginExecutableConsumer<T> fallback
    ) {
        try {
            return c.executeConsumer();
        } catch (Exception e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            error.accept(e);
            return fallback.accept();
        }
    }

    static <T> T ofUnchecked(String message, PluginConsumer<T> c) {
        return ofUnchecked(c);
    }

    static <T> T ofUnchecked(String message, PluginConsumer<T> c, T fallback) {
        return ofUnchecked(c, Exception::printStackTrace, () -> fallback);
    }
}
