package me.blueslime.meteor.bukkit.scoreboards;

import me.blueslime.meteor.minecraft.scoreboards.api.SidebarFrame;

import me.blueslime.meteor.actions.api.ActionContext;
import me.blueslime.meteor.bukkit.execution.BukkitExecution;
import me.blueslime.meteor.text.legacy.LegacyText;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.scoreboard.*;
import org.bukkit.event.*;
import org.bukkit.event.player.PlayerQuitEvent;
import java.util.*;
import java.util.concurrent.*;

/**
 * Classic Bukkit sidebar adapter. One owned board per viewer, updated in place. No overwrite on
 * cleanup.
 */
public final class BukkitScoreboards implements Listener, AutoCloseable {
    private record State(
        Scoreboard previous,
        Scoreboard board,
        Objective objective,
        List<Team> teams
    ) {}

    private final BukkitExecution execution;
    private final LegacyText text = new LegacyText(true);
    private final Map<UUID, State> boards = new ConcurrentHashMap<>();

    public BukkitScoreboards(BukkitExecution execution) {
        this.execution = Objects.requireNonNull(execution);
    }

    public CompletionStage<Void> show(ActionContext context, SidebarFrame frame) {
        return execution.player(
            context,
            p -> {
                update(p, frame);
                return null;
            }
        );
    }

    public void update(Player p, SidebarFrame frame) {
        execution.requirePlayerLane(p.getUniqueId());
        // The server scoreboard manager is not region-thread safe. Use packet sidebars on Folia.
        if (!Bukkit.isPrimaryThread()) {
            throw new UnsupportedOperationException(
                "Native scoreboard requires classic main thread"
            );
        }
        State s = boards.get(p.getUniqueId());
        if (s != null && p.getScoreboard() != s.board()) {
            boards.remove(p.getUniqueId(), s);
            s = null;
        }
        if (s == null) {
            var previous = p.getScoreboard();
            var board = Objects.requireNonNull(Bukkit.getScoreboardManager()).getNewScoreboard();
            var objective = board.registerNewObjective("meteor", Criteria.DUMMY, " ");
            objective.setDisplaySlot(DisplaySlot.SIDEBAR);
            var teams = new ArrayList<Team>();
            for (int i = 0; i < 15; i++) {
                var team = board.registerNewTeam("meteor" + i);
                team.addEntry(entry(i));
                teams.add(team);
            }
            s = new State(previous, board, objective, List.copyOf(teams));
            boards.put(p.getUniqueId(), s);
            p.setScoreboard(board);
        }
        String title = text.render(frame.title());
        if (!title.equals(s.objective().getDisplayName())) {
            s.objective().setDisplayName(title);
        }
        for (int i = 0; i < 15; i++) {
            if (i >= frame.lines().size()) {
                s.board().resetScores(entry(i));
                continue;
            }
            var team = s.teams().get(i);
            String line = text.render(frame.lines().get(i));
            if (!line.equals(team.getPrefix())) {
                team.setPrefix(line);
            }
            var score = s.objective().getScore(entry(i));
            if (!score.isScoreSet() || score.getScore() != 15 - i) {
                score.setScore(15 - i);
            }
        }
    }

    private static String entry(int i) {
        return "§" + "0123456789abcde".charAt(i) + "§r";
    }

    public CompletionStage<Void> hide(ActionContext context) {
        return execution.player(
            context,
            p -> {
                hide(p);
                return null;
            }
        );
    }

    public void hide(Player player) {
        execution.requirePlayerLane(player.getUniqueId());
        State s = boards.remove(player.getUniqueId());
        if (s != null && player.getScoreboard() == s.board()) {
            player.setScoreboard(s.previous());
        }
    }

    @EventHandler
    public void quit(PlayerQuitEvent e) {
        hide(e.getPlayer());
    }

    @Override
    public void close() {
        if (!boards.isEmpty()) {
            throw new IllegalStateException("Hide sidebars on native lanes before close");
        }
        HandlerList.unregisterAll(this);
    }
}
