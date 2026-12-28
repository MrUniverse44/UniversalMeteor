package me.blueslime.meteor.platforms.scheduler;

import me.blueslime.meteor.platforms.api.scheduler.*;
import java.util.*;
import java.util.function.Consumer;

/** Explicit per-target adapter routing. No implicit cross-target fallback. */
public final class RoutingSchedulerDispatch implements SchedulerDispatch {
    private final Map<ExecutionTarget.Kind, SchedulerDispatch> routes;

    public RoutingSchedulerDispatch(Map<ExecutionTarget.Kind, SchedulerDispatch> routes) {
        this.routes = Map.copyOf(routes);
    }

    @Override
    public boolean supports(ExecutionTarget target, ScheduleDelay delay) {
        var adapter = routes.get(target.kind());
        return adapter != null && adapter.supports(target, delay);
    }

    @Override
    public boolean isOn(ExecutionTarget target) {
        var adapter = routes.get(target.kind());
        return adapter != null && adapter.isOn(target);
    }

    @Override
    public Ticket dispatch(
        ExecutionTarget target,
        ScheduleDelay delay,
        Runnable run,
        Consumer<Throwable> reject
    ) {
        if (!supports(target, delay)) {
            throw new UnsupportedOperationException("No dispatch route: " + target.kind());
        }
        return routes.get(target.kind()).dispatch(target, delay, run, reject);
    }

    @Override
    public synchronized void close() {
        var unique = Collections.newSetFromMap(new IdentityHashMap<SchedulerDispatch, Boolean>());
        unique.addAll(routes.values());
        RuntimeException failure = null;
        for (var adapter : unique) {
            if (closed.contains(adapter)) {
                continue;
            }
            try {
                adapter.close();
                closed.add(adapter);
            } catch (RuntimeException ex) {
                if (failure == null) {
                    failure = ex;
                } else if (failure != ex) {
                    failure.addSuppressed(ex);
                }
            }
        }
        if (failure != null) {
            throw failure;
        }
    }

    private final Set<SchedulerDispatch> closed = Collections.newSetFromMap(new IdentityHashMap<>());
}
