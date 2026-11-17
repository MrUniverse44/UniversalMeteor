package me.blueslime.meteor.paper.extras.actions.runtime;

import me.blueslime.meteor.paper.extras.actions.api.ActionResult;
import me.blueslime.meteor.paper.extras.runtime.context.ExecutionContext;
import me.blueslime.meteor.paper.extras.runtime.context.ContextKey;
import me.blueslime.meteor.paper.extras.actions.exception.MissingActionContextException;

import java.util.List;
import java.util.Set;
import me.blueslime.meteor.paper.extras.runtime.RuntimeValue;
import me.blueslime.meteor.paper.extras.actions.api.PreparedActionInstruction;
import java.util.ArrayList;

public final class ActionPlan {

    public static final ActionPlan EMPTY =
            new ActionPlan(List.of());

    private final List<CompiledAction> actions;
    private final Set<String> staticSkulls;
    private final List<RuntimeValue<String>> dynamicSkulls;

    public ActionPlan(
            List<CompiledAction> actions
    ) {
        this(actions, Set.of(), List.of());
    }

    public ActionPlan(List<CompiledAction> actions, Set<String> staticSkulls,
                      List<RuntimeValue<String>> dynamicSkulls) {
        this.actions = List.copyOf(actions);
        this.staticSkulls = Set.copyOf(staticSkulls);
        this.dynamicSkulls = List.copyOf(dynamicSkulls);
    }

    /** Static skulls discovered while compiling the .actions source. */
    public Set<String> staticSkulls() { return staticSkulls; }

    /** Skulls whose names depend on the invocation's variables or placeholders. */
    public List<RuntimeValue<String>> dynamicSkulls() { return dynamicSkulls; }

    /**
     * Freeze eligible operations before the first effect of an invocation.
     * Only parameter-only packet visuals can be safely staged; once an action
     * may alter variables or another arbitrary context, later expressions
     * must retain their original sequential evaluation semantics.
     */
    public ActionPlan stage(ExecutionContext context) throws Exception {
        List<CompiledAction> frozen = new ArrayList<>(actions.size());
        boolean canFreeze = true;
        for (CompiledAction action : actions) {
            context.cancellation().throwIfCancelled();
            if (canFreeze && action.instruction() instanceof PreparedActionInstruction prepared) {
                for (ContextKey<?> requirement : action.requirements()) {
                    if (!context.contains(requirement)) throw new MissingActionContextException(requirement);
                }
                Runnable operation = prepared.prepare(context);
                frozen.add(new CompiledAction(action.id(), action.requirements(),
                        ctx -> {
                            if (ctx != context) throw new IllegalArgumentException("Prepared invocation context mismatch");
                            operation.run();
                            return ActionResult.CONTINUE;
                        }));
            } else {
                frozen.add(action);
                // Built-in packet entities and sound actions don't update
                // the expressions' scope. Custom actions cannot be assumed pure.
                if (!isScopeNeutral(action.id())) canFreeze = false;
            }
        }
        return new ActionPlan(frozen, staticSkulls, dynamicSkulls);
    }

    private static boolean isScopeNeutral(String id) {
        return switch (id) {
            case "create-packet-entity", "set-packet-entity", "destroy-packet-entity",
                 "particle", "play-effect", "sound" -> true;
            default -> false;
        };
    }

    public ActionResult execute(
            ExecutionContext context
    ) throws Exception {

        for (CompiledAction action : actions) {
            context.cancellation()
                    .throwIfCancelled();

            validateRequirements(
                    context,
                    action
            );

            ActionResult result =
                    action.instruction()
                            .execute(context);

            if (result == ActionResult.STOP) {
                return ActionResult.STOP;
            }
        }

        return ActionResult.CONTINUE;
    }

    private void validateRequirements(
            ExecutionContext context,
            CompiledAction action
    ) {
        for (ContextKey<?> requirement :
                action.requirements()) {

            if (!context.contains(requirement)) {
                throw new MissingActionContextException(
                        requirement
                );
            }
        }
    }

    public List<CompiledAction> actions() {
        return actions;
    }

    public int size() {
        return actions.size();
    }

    public boolean isEmpty() {
        return actions.isEmpty();
    }
}
