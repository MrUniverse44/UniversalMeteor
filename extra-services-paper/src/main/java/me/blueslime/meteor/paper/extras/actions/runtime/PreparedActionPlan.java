package me.blueslime.meteor.paper.extras.actions.runtime;

import me.blueslime.meteor.paper.extras.actions.dispatch.ActionExecutionOptions;
import me.blueslime.meteor.paper.extras.actions.dispatch.ActionExecutionResult;
import me.blueslime.meteor.paper.extras.actions.ActionService;
import me.blueslime.meteor.paper.extras.runtime.context.ExecutionContext;

import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/**
 * An immutable, compiled script whose static skull resources have been loaded.
 * The ready future must complete before dispatch; no username/profile requests
 * are allowed on the animation timeline. Dynamic skull names are warmed from
 * a context snapshot before enqueueing an invocation.
 * <br>
 * PreparedActionPlan is safe to reuse with different ExecutionContexts.
 */
public final class PreparedActionPlan {
    private final ActionService service;
    private final ActionPlan plan;
    private final Set<String> preloadedSkulls;

    public PreparedActionPlan(ActionService service, ActionPlan plan) {
        this.service = Objects.requireNonNull(service);
        this.plan = Objects.requireNonNull(plan);
        this.preloadedSkulls = plan.staticSkulls();
    }

    public ActionPlan plan() { return plan; }
    public Set<String> preloadedSkulls() { return preloadedSkulls; }
    public int size() { return plan.size(); }

    /** Warm invocation-dependent skins before dispatch (never on a timer callback). */
    public CompletableFuture<ActionPlan> prepareInvocation(ExecutionContext context) {
        return service.stageInvocation(plan, context);
    }

    public CompletableFuture<ActionExecutionResult> execute(
            ExecutionContext context, ActionExecutionOptions options) {
        return service.execute(this, context, options);
    }
}
