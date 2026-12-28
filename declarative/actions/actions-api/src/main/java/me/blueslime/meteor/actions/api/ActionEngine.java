package me.blueslime.meteor.actions.api;

import java.util.UUID;

public interface ActionEngine extends AutoCloseable {
    ActionExecution execute(ActionPlan plan, ActionContext context);

    default ActionExecution execute(
        ActionPlan plan,
        ActionContext context,
        ActionExecutionOptions options
    ) {
        if (!ActionExecutionOptions.defaults().equals(options)) {
            throw new UnsupportedOperationException("Dispatch options unsupported");
        }
        return execute(plan, context);
    }

    int cancelPlayer(UUID player);

    @Override
    void close();
}
