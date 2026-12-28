package me.blueslime.meteor.bukkit.packetevents.scoreboards;

import com.github.retrooper.packetevents.event.*;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.score.ScoreFormat;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import com.github.retrooper.packetevents.wrapper.play.server.*;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerScoreboardObjective.*;
import me.blueslime.meteor.bukkit.packetevents.core.PacketEventsBridge;
import me.blueslime.meteor.text.adventure.AdventureText;
import me.blueslime.meteor.minecraft.scoreboards.api.SidebarFrame;
import me.blueslime.meteor.minecraft.model.PlayerId;
import me.blueslime.meteor.minecraft.players.api.PlayerDirectory;
import java.util.*;
import java.util.concurrent.*;

/**
 * Modern packet sidebars: stable scores, line diffs and best-effort restoration of observed foreign
 * objectives.
 */
public final class PacketSidebars implements AutoCloseable {
    private static final AdventureText ADVENTURE = new AdventureText();

    private record State(
        Object channel,
        UUID session,
        String objective,
        SidebarFrame frame
    ) {}

    private record Observed(
        Object channel,
        SidebarOwnership ownership
    ) {}

    private final PlayerDirectory directory;
    private final Map<UUID, State> active = new HashMap<>();
    private final LinkedHashMap<UUID, Observed> observed = new LinkedHashMap<>(16, .75f, true);
    private final int max;
    private boolean closed;
    private final AutoCloseable observer;

    public PacketSidebars(PlayerDirectory directory, int max) {
        if (max < 1 || max > 100000) {
            throw new IllegalArgumentException("Max viewers");
        }
        this.directory = Objects.requireNonNull(directory);
        this.max = max;
        observer = PacketEventsBridge.listen(
            new PacketListenerAbstract(PacketListenerPriority.MONITOR) {
                @Override
                public void onPacketSend(PacketSendEvent event) {
                    if (event.isCancelled() || event.getUser().getUUID() == null) {
                        return;
                    }
                    var type = event.getPacketType();
                    if (type == PacketType.Play.Server.DISPLAY_SCOREBOARD) {
                        var packet = new WrapperPlayServerDisplayScoreboard(event);
                        if (packet.getPosition() == 1) {
                            observe(
                                event.getUser().getUUID(),
                                event.getChannel(),
                                packet.getScoreName(),
                                false
                            );
                        }
                    } else if (type == PacketType.Play.Server.SCOREBOARD_OBJECTIVE) {
                        var packet = new WrapperPlayServerScoreboardObjective(event);
                        if (packet.getMode() == ObjectiveMode.REMOVE) {
                            observe(
                                event.getUser().getUUID(),
                                event.getChannel(),
                                packet.getName(),
                                true
                            );
                        }
                    }
                }

                @Override
                public void onUserDisconnect(UserDisconnectEvent event) {
                    disconnect(event.getUser().getUUID(), event.getUser().getChannel());
                }
            }
        );
    }

    private synchronized void disconnect(UUID viewer, Object channel) {
        var state = active.get(viewer);
        if (state != null && state.channel() == channel) {
            active.remove(viewer);
        }
        var seen = observed.get(viewer);
        if (seen != null && seen.channel() == channel) {
            observed.remove(viewer);
        }
    }

    private synchronized void observe(
        UUID viewer,
        Object channel,
        String objective,
        boolean removal
    ) {
        if (closed
            || PacketEventsBridge.require().getProtocolManager().getChannel(viewer) != channel) {
            return;
        }
        var seen = state(viewer, channel);
        if (seen == null) {
            return;
        }
        if (removal) {
            seen.foreignRemove(objective);
        } else {
            seen.foreignDisplay(objective);
        }
    }

    private SidebarOwnership state(UUID viewer, Object channel) {
        var existing = observed.get(viewer);
        if (existing != null && existing.channel() == channel) {
            return existing.ownership();
        }
        if (existing != null) {
            observed.remove(viewer);
        }
        if (observed.size() >= max) {
            var victim = observed.keySet().stream()
                .filter(id -> !active.containsKey(id))
                .findFirst()
                .orElse(null);
            if (victim == null) {
                return null;
            }
            observed.remove(victim);
        }
        var next = new SidebarOwnership();
        observed.put(viewer, new Observed(channel, next));
        return next;
    }

    /**
     * Silent writes prevent packets emitted by this service from appearing as external objective changes in the
     * observer.
     */
    private void send(Object channel, PacketWrapper<?> packet) {
        PacketEventsBridge.require().getProtocolManager().sendPacketSilently(channel, packet);
    }

    private static String entry(int i) {
        return "meteor_line_" + i;
    }

    public CompletionStage<Void> show(UUID viewer, SidebarFrame frame) {
        return show(viewer, null, frame);
    }

    public synchronized CompletionStage<Void> show(UUID viewer, UUID expected, SidebarFrame frame) {
        try {
            if (closed) {
                throw new IllegalStateException("Sidebars closed");
            }
            var protocol = PacketEventsBridge.require().getProtocolManager();
            var session = directory
                .find(new PlayerId(viewer))
                .orElseThrow(() -> new CancellationException("Viewer offline"))
                .session();
            if (expected != null && !expected.equals(session)) {
                throw new CancellationException("Sidebar session retired");
            }
            Object ch = protocol.getChannel(viewer);
            if (ch == null) {
                throw new CancellationException("Viewer disconnected");
            }
            if (protocol.getClientVersion(ch).isOlderThan(ClientVersion.V_1_21)) {
                throw new UnsupportedOperationException("Modern score format requires 1.21+");
            }
            if (directory
                .find(new PlayerId(viewer))
                .filter(p -> p.session().equals(session))
                .isEmpty()) {
                throw new CancellationException("Viewer session changed");
            }
            var previous = active.get(viewer);
            if (previous != null
                && (!previous.session().equals(session) || previous.channel() != ch)) {
                active.remove(viewer);
                previous = null;
            }
            if (previous == null && active.size() >= max) {
                throw new RejectedExecutionException("Sidebar viewer limit");
            }
            var ownership = state(viewer, ch);
            if (ownership == null) {
                throw new RejectedExecutionException("Sidebar ownership capacity");
            }
            String objective = previous == null
                ? "m" + UUID.randomUUID().toString().replace("-", "").substring(0, 15)
                : previous.objective();
            var next = new State(ch, session, objective, frame);
            boolean claim = ownership.claim(objective);
            try {
                if (previous == null || !previous.frame().title().equals(frame.title())) {
                    send(
                        ch,
                        new WrapperPlayServerScoreboardObjective(
                            objective,
                            previous == null ? ObjectiveMode.CREATE : ObjectiveMode.UPDATE,
                            ADVENTURE.render(frame.title()),
                            RenderType.INTEGER,
                            ScoreFormat.blankScore()
                        )
                    );
                }
                for (int i = 0; i < frame.lines().size(); i++) {
                    if (previous == null
                        || i >= previous.frame().lines().size()
                        || !previous.frame().lines().get(i).equals(frame.lines().get(i))) {
                        send(
                            ch,
                            new WrapperPlayServerUpdateScore(
                                entry(i),
                                WrapperPlayServerUpdateScore.Action.CREATE_OR_UPDATE_ITEM,
                                objective,
                                15 - i,
                                ADVENTURE.render(frame.lines().get(i)),
                                ScoreFormat.blankScore()
                            )
                        );
                    }
                }
                if (previous != null) {
                    for (int i = frame.lines().size(); i < previous.frame().lines().size(); i++) {
                        send(ch, new WrapperPlayServerResetScore(entry(i), objective));
                    }
                }
                if (claim) {
                    send(ch, new WrapperPlayServerDisplayScoreboard(1, objective));
                }
                active.put(viewer, next);
            } catch (RuntimeException e) {
                active.remove(viewer);
                try {
                    remove(next, ownership);
                } catch (RuntimeException ignored) {}
                throw e;
            }
            return CompletableFuture.completedFuture(null);
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    private void remove(State s, SidebarOwnership ownership) {
        send(
            s.channel(),
            new WrapperPlayServerScoreboardObjective(
                s.objective(),
                ObjectiveMode.REMOVE,
                net.kyori.adventure.text.Component.empty(),
                RenderType.INTEGER,
                ScoreFormat.blankScore()
            )
        );
        if (ownership != null) {
            ownership
                .release(s.objective())
                .ifPresent(
                    old -> send(
                        s.channel(),
                        new WrapperPlayServerDisplayScoreboard(1, old)
                    )
                );
        }
    }

    private boolean live(UUID viewer, State state) {
        return directory
            .find(new PlayerId(viewer))
            .filter(p -> p.session().equals(state.session()))
            .isPresent()
            && PacketEventsBridge.require().getProtocolManager().getChannel(viewer) == state.channel();
    }

    public CompletionStage<Void> hide(UUID viewer) {
        return hide(viewer, null);
    }

    public synchronized CompletionStage<Void> hide(UUID viewer, UUID expected) {
        try {
            var s = active.get(viewer);
            if (s != null && expected != null && !expected.equals(s.session())) {
                return CompletableFuture.completedFuture(null);
            }
            if (s != null) {
                active.remove(viewer, s);
            }
            if (s != null && live(viewer, s)) {
                var seen = observed.get(viewer);
                remove(s, seen != null && seen.channel() == s.channel() ? seen.ownership() : null);
            }
            return CompletableFuture.completedFuture(null);
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    @Override
    public void close() {
        List<UUID> ids;
        synchronized (this) {
            if (closed) {
                return;
            }
            closed = true;
            ids = List.copyOf(active.keySet());
        }
        RuntimeException failure = null;
        for (var id : ids) {
            try {
                hide(id).toCompletableFuture().join();
            } catch (RuntimeException e) {
                if (failure == null) {
                    failure = e;
                } else {
                    failure.addSuppressed(e);
                }
            }
        }
        try {
            observer.close();
        } catch (Exception e) {
            if (failure == null) {
                failure = new IllegalStateException("Sidebar observer cleanup", e);
            } else {
                failure.addSuppressed(e);
            }
        }
        synchronized (this) {
            observed.clear();
        }
        if (failure != null) {
            throw failure;
        }
    }
}
