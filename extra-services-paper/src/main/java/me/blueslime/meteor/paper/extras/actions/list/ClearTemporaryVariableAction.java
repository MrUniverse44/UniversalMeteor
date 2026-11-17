package me.blueslime.meteor.paper.extras.actions.list;

import me.blueslime.meteor.paper.extras.actions.api.Action;
import me.blueslime.meteor.paper.extras.actions.api.ActionInstruction;
import me.blueslime.meteor.paper.extras.actions.api.ActionResult;
import me.blueslime.meteor.paper.extras.actions.compiler.ActionCompileContext;
import me.blueslime.meteor.paper.extras.actions.compiler.ActionNode;
import me.blueslime.meteor.paper.extras.runtime.RuntimeValue;

import java.util.Set;

public final class ClearTemporaryVariableAction implements Action {

    @Override
    public String id() {
        return "clear-temp-variable";
    }

    @Override
    public Set<String> aliases() {
        return Set.of("unset-variable", "clear-variable");
    }

    @Override
    public ActionInstruction compile(ActionNode node, ActionCompileContext compile) {
        String key = node.attribute("id", node.attribute("name"));
        if (key == null || key.isBlank()) throw new IllegalArgumentException("clear-temp-variable requires name=");
        RuntimeValue<String> name = compile.values().compileString(key);
        return context -> {
            context.scope().remove(name.resolve(context));
            return ActionResult.CONTINUE;
        };
    }

}
