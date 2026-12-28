package me.blueslime.meteor.actions.api;

import java.util.concurrent.CompletionStage;

/**
 * Prepare resolves detached parameters. Applying a prepared instruction performs the side effect.
 */
@FunctionalInterface
public interface ActionInstruction {
    Prepared prepare(ActionContext context) throws Exception;

    enum Result {
        CONTINUE,
        STOP
    }

    @FunctionalInterface
    interface Prepared {
        /**
         * Terminal only when the effect has exited. External owners also drain their own scheduler
         * or I/O scopes.
         */
        CompletionStage<Result> execute() throws Exception;
    }
}
