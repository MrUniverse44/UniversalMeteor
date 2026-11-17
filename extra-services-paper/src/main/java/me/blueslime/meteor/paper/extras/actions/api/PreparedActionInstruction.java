package me.blueslime.meteor.paper.extras.actions.api;

import me.blueslime.meteor.paper.extras.runtime.context.ExecutionContext;

/**
 * Evaluates dynamic parameters once on the plan's dispatch thread. The later
 * timed callback only performs the prepared side effect.
 */
public interface PreparedActionInstruction extends ActionInstruction {
    Runnable prepare(ExecutionContext context) throws Exception;

    @Override
    default ActionResult execute(ExecutionContext context) throws Exception {
        prepare(context).run();
        return ActionResult.CONTINUE;
    }
}
