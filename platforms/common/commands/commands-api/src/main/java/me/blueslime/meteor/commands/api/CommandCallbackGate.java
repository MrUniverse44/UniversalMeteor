package me.blueslime.meteor.commands.api;

import java.util.concurrent.Callable;

/**
 * Trusted lifecycle bridge. All plugin-supplied parse/suggest/affinity/handler callbacks pass
 * through this gate.
 */
public interface CommandCallbackGate {
    <T> T invoke(Callable<T> work) throws Exception;

    static CommandCallbackGate direct() {
        return new CommandCallbackGate() {
            @Override
            public <T> T invoke(Callable<T> work) throws Exception {
                return work.call();
            }
        };
    }
}
