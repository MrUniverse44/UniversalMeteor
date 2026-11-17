package me.blueslime.meteor.paper.extras.actions.list;

import me.blueslime.meteor.paper.extras.actions.api.Action;
import me.blueslime.meteor.paper.extras.actions.api.ActionInstruction;
import me.blueslime.meteor.paper.extras.actions.api.ActionResult;
import me.blueslime.meteor.paper.extras.actions.compiler.ActionCompileContext;
import me.blueslime.meteor.paper.extras.actions.compiler.ActionNode;
import me.blueslime.meteor.paper.extras.runtime.RuntimeValue;

import java.util.Set;

/** ${name} resolves against this ExecutionContext's scope. */
public final class SetTemporaryVariableAction implements Action {

    @Override
    public String id() {
        return "set-temp-variable";
    }

    @Override
    public Set<String> aliases() {
        return Set.of("set-variable", "temp-variable");
    }

    @Override
    public ActionInstruction compile(ActionNode node, ActionCompileContext compile) {
        String key = node.attribute("id", node.attribute("name"));
        if (key == null || key.isBlank()) throw new IllegalArgumentException("set-temp-variable requires name=");
        RuntimeValue<String> name = compile.values().compileString(key);
        RuntimeValue<String> value = compile.values().compileString(
                node.attribute("value", node.payload()));
        boolean numeric = node.booleanAttribute("math", false) || node.booleanAttribute("numeric", false);
        RuntimeValue<Double> computed = numeric ? compile.values().compileDouble(
                node.attribute("value", node.payload())) : null;
        return context -> {
            context.scope().set(name.resolve(context),
                    computed == null ? value.resolve(context) : computed.resolve(context));
            return ActionResult.CONTINUE;
        };
    }

}
