package me.blueslime.meteor.bukkit.menus;

import me.blueslime.meteor.actions.api.ActionExecution;
import java.util.*;

/** Cancels generation-owned actions when their UI is no longer active. */
final class MenuActionScope {
    private final Map<UUID, ActionExecution> active = new HashMap<>();
    private boolean retired;
    private UUID continuation;

    void track(UUID invocation, ActionExecution execution) {
        boolean cancel, tracked;
        synchronized (this) {
            tracked = !retired;
            cancel = retired && !Objects.equals(continuation, invocation);
            if (tracked) {
                active.put(invocation, execution);
            }
        }
        if (cancel) {
            execution.cancel();
        } else if (tracked) {
            execution
                .result()
                .whenComplete(
                    (result, error) -> {
                        synchronized (this) {
                            active.remove(invocation, execution);
                        }
                    }
                );
        }
    }

    /**
     * The invocation that explicitly initiated the close/open transition is allowed to finish (e.g.
     * close-menu followed by a transfer).
     */
    void retire(UUID except) {
        List<ActionExecution> toCancel;
        synchronized (this) {
            if (retired) {
                return;
            }
            retired = true;
            continuation = except;
            toCancel = active.entrySet().stream()
                .filter(e -> !e.getKey().equals(except))
                .map(Map.Entry::getValue)
                .toList();
            active.clear();
        }
        for (var execution : toCancel) {
            execution.cancel();
        }
    }
}
