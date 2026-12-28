package me.blueslime.meteor.bukkit.scoreboards;

import me.blueslime.meteor.minecraft.scoreboards.catalog.SidebarCatalog;

import me.blueslime.meteor.minecraft.scoreboards.api.SidebarFrame;

import me.blueslime.meteor.actions.api.ActionContext;
import me.blueslime.meteor.bukkit.execution.BukkitExecution;
import org.bukkit.event.*;
import org.bukkit.event.player.PlayerQuitEvent;
import java.util.*;
import java.util.concurrent.*;

/**
 * Bounded per-viewer rule refresh with monotonic generation checks. Only changed prepared frames
 * reach the native board.
 */
public final class SidebarController implements Listener, AutoCloseable {
    private static final class State {
        final String session;
        long generation;
        Optional<SidebarFrame> applied = Optional.empty();
        boolean initialized;

        State(String session) {
            this.session = session;
        }
    }

    private final BukkitExecution execution;
    private final BukkitScoreboards nativeBoard;
    private final SidebarCatalog catalog;
    private final int capacity;
    private final Map<UUID, State> viewers = new HashMap<>();
    private long sequence;
    private boolean closed;

    public SidebarController(
        BukkitExecution execution,
        BukkitScoreboards nativeBoard,
        SidebarCatalog catalog,
        int capacity
    ) {
        this.execution = Objects.requireNonNull(execution);
        this.nativeBoard = Objects.requireNonNull(nativeBoard);
        this.catalog = Objects.requireNonNull(catalog);
        if (capacity < 1) {
            throw new IllegalArgumentException("Sidebar capacity");
        }
        this.capacity = capacity;
    }

    /**
     * Capture context on the owning player thread. Condition/template evaluation uses only detached
     * values.
     */
    public CompletionStage<Boolean> refresh(ActionContext context) {
        UUID player = context.requirePlayer();
        String session = Objects.requireNonNull(
            context.attributes().get(BukkitExecution.SESSION),
            "Player session required"
        );
        execution.check(context);
        State state;
        long ticket;
        synchronized (this) {
            if (closed) {
                throw new RejectedExecutionException("Sidebar controller closed");
            }
            state = viewers.get(player);
            if (state == null || !state.session.equals(session)) {
                if (state == null && viewers.size() >= capacity) {
                    throw new RejectedExecutionException("Sidebar capacity");
                }
                state = new State(session);
                viewers.put(player, state);
            }
            ticket = ++sequence;
            state.generation = ticket;
        }
        // Reserve generation before rendering so older slow refreshes cannot replace newer results.
        Optional<SidebarFrame> frame = catalog.select(context);
        State expected = state;
        return execution.player(
            context,
            nativePlayer -> {
                synchronized (this) {
                    if (closed
                        || viewers.get(player) != expected
                        || expected.generation != ticket) {
                        return false;
                    }
                    if (expected.initialized && expected.applied.equals(frame)) {
                        return false;
                    }
                }
                if (frame.isPresent()) {
                    nativeBoard.update(nativePlayer, frame.get());
                } else {
                    nativeBoard.hide(nativePlayer);
                }
                synchronized (this) {
                    if (viewers.get(player) == expected) {
                        expected.applied = frame;
                        expected.initialized = true;
                    }
                }
                return true;
            }
        );
    }

    /** Remove controller cache. BukkitScoreboards listener owns native restoration on quit. */
    @EventHandler
    public synchronized void disconnect(PlayerQuitEvent event) {
        viewers.remove(event.getPlayer().getUniqueId());
    }

    @Override
    public synchronized void close() {
        closed = true;
        viewers.clear();
        HandlerList.unregisterAll(this);
    }
}
