package me.blueslime.meteor.bukkit.scoreboards;

import me.blueslime.meteor.actions.api.ActionContext;
import me.blueslime.meteor.bukkit.execution.BukkitExecution;
import me.blueslime.meteor.minecraft.players.api.PlayerSnapshot;
import me.blueslime.meteor.minecraft.scoreboards.api.SidebarFrame;
import me.blueslime.meteor.minecraft.scoreboards.runtime.SidebarRefreshLoop;
import org.bukkit.entity.Player;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Function;

/** Capture native values on player lane, render a classic board on the classic server lane. */
public final class BukkitSidebarPort implements SidebarRefreshLoop.Port {
    private final BukkitExecution execution;
    private final BukkitScoreboards boards;
    private final Function<Player, ActionContext> capture;

    public BukkitSidebarPort(
        BukkitExecution execution,
        BukkitScoreboards boards,
        Function<Player, ActionContext> capture
    ) {
        this.execution = Objects.requireNonNull(execution);
        this.boards = Objects.requireNonNull(boards);
        this.capture = Objects.requireNonNull(capture);
    }

    /** Reusable player-lane capture for the packet sidebar port too. */
    public static CompletionStage<SidebarRefreshLoop.Captured> capture(
        BukkitExecution execution,
        Function<Player, ActionContext> capture,
        PlayerSnapshot expected
    ) {
        var fence = new ActionContext(
            Optional.of(expected.id().value()),
            Map.of(),
            Map.of(BukkitExecution.SESSION, expected.session().toString())
        );
        return execution.player(
            fence,
            p -> {
                var ctx = capture.apply(p);
                execution.check(ctx);
                return new SidebarRefreshLoop.Captured(
                    UUID.fromString(ctx.attributes().get(BukkitExecution.SESSION)),
                    ctx
                );
            }
        );
    }

    @Override
    public CompletionStage<SidebarRefreshLoop.Captured> capture(PlayerSnapshot expected) {
        return capture(execution, capture, expected);
    }

    @Override
    public CompletionStage<Void> render(
        PlayerSnapshot expected,
        SidebarRefreshLoop.Captured context,
        Optional<SidebarFrame> frame
    ) {
        if (!expected.session().equals(context.session())) {
            return CompletableFuture.failedStage(
                new CancellationException("Sidebar session retired")
            );
        }
        return frame.isPresent()
            ? boards.show(context.context(), frame.get())
            : boards.hide(context.context());
    }
}
