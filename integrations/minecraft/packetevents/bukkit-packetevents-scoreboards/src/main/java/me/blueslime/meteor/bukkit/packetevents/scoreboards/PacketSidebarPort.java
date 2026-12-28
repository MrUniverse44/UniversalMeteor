package me.blueslime.meteor.bukkit.packetevents.scoreboards;

import me.blueslime.meteor.minecraft.players.api.PlayerSnapshot;
import me.blueslime.meteor.minecraft.scoreboards.api.SidebarFrame;
import me.blueslime.meteor.minecraft.scoreboards.runtime.SidebarRefreshLoop;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Function;

/** SDK capture is supplied by the host. Packet send is fenced to its exact viewer session. */
public final class PacketSidebarPort implements SidebarRefreshLoop.Port {
    private final PacketSidebars boards;
    private final Function<PlayerSnapshot, CompletionStage<SidebarRefreshLoop.Captured>> capture;

    public PacketSidebarPort(
        PacketSidebars boards,
        Function<PlayerSnapshot, CompletionStage<SidebarRefreshLoop.Captured>> capture
    ) {
        this.boards = Objects.requireNonNull(boards);
        this.capture = Objects.requireNonNull(capture);
    }

    @Override
    public CompletionStage<SidebarRefreshLoop.Captured> capture(PlayerSnapshot expected) {
        return capture.apply(expected);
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
            ? boards.show(expected.id().value(), expected.session(), frame.get())
            : boards.hide(expected.id().value(), expected.session());
    }
}
