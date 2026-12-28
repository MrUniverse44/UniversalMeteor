package me.blueslime.meteor.extensions.runtime;

import me.blueslime.meteor.core.concurrency.*;
import me.blueslime.meteor.core.time.*;
import me.blueslime.meteor.extensions.api.ManagedWork;

/**
 * Adapts core handles without exposing raw results or user continuations. Terminal handles detach
 * from core state, so a retained ManagedWork does not retain a module-defined failure.
 */
final class OwnedWork implements ManagedWork {
    private TaskHandle<Void> task;
    private TimerHandle timer;
    private Snapshot retired;

    private OwnedWork(TaskHandle<Void> task, TimerHandle timer) {
        this.task = task;
        this.timer = timer;
    }

    static OwnedWork task(TaskHandle<Void> handle) {
        var owned = new OwnedWork(handle, null);
        // Only a framework-owned scalar conversion. No extension callback on completion.
        handle.result().whenComplete((ignored, failure) -> owned.snapshot());
        return owned;
    }

    static OwnedWork timer(TimerHandle handle) {
        return new OwnedWork(null, handle);
    }

    @Override
    public synchronized boolean cancel() {
        if (retired != null) {
            return false;
        }
        return task != null ? task.cancel() : timer.cancel();
    }

    @Override
    public synchronized Snapshot snapshot() {
        if (retired != null) {
            return retired;
        }
        if (task != null) {
            var state = switch (task.state()) {
            case QUEUED -> State.WAITING;
            case RUNNING -> State.RUNNING;
            case CANCELLING -> State.CANCELLING;
            case SUCCEEDED -> State.SUCCEEDED;
            case FAILED -> State.FAILED;
            case CANCELLED -> State.CANCELLED;
            };
            var result = task.resultNow();
            var failure = result.map(
                value -> switch (value) {
                case TaskResult.Success<Void> ignored -> null;
                case TaskResult.Failure<Void>(var cause) ->
                    scalar(cause);
                case TaskResult.Cancelled<Void>(var reason, var cause) ->
                    scalar(cause);
                }
            )
                .orElse(null);
            // Task state can become terminal slightly before the result publication.
            var observed = new Snapshot(state, failure);
            if (observed.terminal() && result.isPresent()) {
                retired = observed;
                task = null;
            }
            return observed;
        }
        var value = timer.snapshot();
        var state = switch (value.state()) {
        case WAITING -> State.WAITING;
        case RUNNING -> State.RUNNING;
        case CANCELLING -> State.CANCELLING;
        case COMPLETED -> State.SUCCEEDED;
        case FAILED -> State.FAILED;
        case CANCELLED -> State.CANCELLED;
        };
        var observed = new Snapshot(state, scalar(value.failure()));
        if (observed.terminal()) {
            retired = observed;
            timer = null;
        }
        return observed;
    }

    private static String scalar(Throwable failure) {
        // Never invoke getMessage() on a plugin-defined Throwable outside its managed TCCL.
        return failure == null ? null : failure.getClass().getName();
    }
}
