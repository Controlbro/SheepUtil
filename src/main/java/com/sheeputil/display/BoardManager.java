package com.sheeputil.display;

import com.sheeputil.SheepUtil;
import com.sheeputil.events.EventManager;
import com.sheeputil.util.Fmt;
import com.sheeputil.util.Msg;
import com.sheeputil.util.Placeholders;
import io.papermc.paper.scoreboard.numbers.NumberFormat;
import org.bukkit.Bukkit;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.scoreboard.Criteria;
import org.bukkit.scoreboard.DisplaySlot;
import org.bukkit.scoreboard.Objective;
import org.bukkit.scoreboard.Score;
import org.bukkit.scoreboard.Scoreboard;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Per-player sidebar: event leaderboard while an event runs, otherwise the idle board. */
public class BoardManager implements Listener {

    private static final int MAX_LINES = 15;

    private static class Board {
        final Scoreboard scoreboard;
        final Objective objective;
        final String[] lines = new String[MAX_LINES];
        int size = -1;
        String title = "";

        Board() {
            scoreboard = Bukkit.getScoreboardManager().getNewScoreboard();
            objective = scoreboard.registerNewObjective("sheeputil", Criteria.DUMMY, Msg.parse(" "));
            objective.setDisplaySlot(DisplaySlot.SIDEBAR);
            objective.numberFormat(NumberFormat.blank());
        }
    }

    private final SheepUtil plugin;
    private final Map<UUID, Board> boards = new HashMap<>();

    public BoardManager(SheepUtil plugin) {
        this.plugin = plugin;
    }

    public void tick() {
        FileConfiguration cfg = plugin.getConfig();
        boolean enabled = cfg.getBoolean("scoreboard.enabled", true);
        EventManager.ActiveEvent ev = plugin.events().active();
        for (Player p : Bukkit.getOnlinePlayers()) {
            boolean show = enabled && !plugin.events().isHidden(p.getUniqueId())
                    && (ev != null || cfg.getBoolean("scoreboard.idle.enabled", true));
            if (!show) {
                remove(p);
                continue;
            }
            String title;
            List<String> lines;
            if (ev != null) {
                title = cfg.getString("scoreboard.event.title", "<gold><bold>EVENT");
                lines = eventLines(p, ev, cfg);
            } else {
                title = cfg.getString("scoreboard.idle.title", "");
                lines = new ArrayList<>(cfg.getStringList("scoreboard.idle.lines"));
            }
            update(p, Placeholders.apply(p, title), lines);
        }
    }

    private List<String> eventLines(Player p, EventManager.ActiveEvent ev, FileConfiguration cfg) {
        List<String> lines = new ArrayList<>(cfg.getStringList("scoreboard.event.header"));
        int topSize = Math.max(1, cfg.getInt("scoreboard.event.top-size", 10));
        List<String> footer = cfg.getStringList("scoreboard.event.footer");
        topSize = Math.min(topSize, MAX_LINES - lines.size() - footer.size());
        List<Map.Entry<UUID, Long>> sorted = ev.sorted();
        String entry = cfg.getString("scoreboard.event.entry", "#{rank} {player} - {score}");
        if (sorted.isEmpty()) {
            lines.add(cfg.getString("scoreboard.event.empty", "No scores yet"));
        } else {
            for (int i = 0; i < Math.min(topSize, sorted.size()); i++) {
                Map.Entry<UUID, Long> e = sorted.get(i);
                lines.add(entry.replace("{rank}", String.valueOf(i + 1))
                        .replace("{player}", Msg.escape(ev.name(e.getKey())))
                        .replace("{score}", Fmt.number(e.getValue())));
            }
        }
        lines.addAll(footer);
        return lines;
    }

    private void update(Player p, String title, List<String> rawLines) {
        Board b = boards.get(p.getUniqueId());
        if (b == null) {
            b = new Board();
            boards.put(p.getUniqueId(), b);
            p.setScoreboard(b.scoreboard);
        } else if (p.getScoreboard() != b.scoreboard) {
            p.setScoreboard(b.scoreboard);
        }
        if (!title.equals(b.title)) {
            b.objective.displayName(Msg.parse(title));
            b.title = title;
        }
        int size = Math.min(MAX_LINES, rawLines.size());
        boolean resized = size != b.size;
        for (int i = 0; i < size; i++) {
            String line = Placeholders.apply(p, rawLines.get(i));
            if (resized || !line.equals(b.lines[i])) {
                Score score = b.objective.getScore("l" + i);
                score.setScore(size - i);
                score.customName(Msg.parse(line));
                b.lines[i] = line;
            }
        }
        if (resized) {
            for (int i = size; i < MAX_LINES; i++) {
                if (b.lines[i] != null) {
                    b.scoreboard.resetScores("l" + i);
                    b.lines[i] = null;
                }
            }
            b.size = size;
        }
    }

    private void remove(Player p) {
        Board b = boards.remove(p.getUniqueId());
        if (b != null && p.getScoreboard() == b.scoreboard) {
            p.setScoreboard(Bukkit.getScoreboardManager().getMainScoreboard());
        }
    }

    public void removeAll() {
        for (Player p : Bukkit.getOnlinePlayers()) remove(p);
        boards.clear();
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        boards.remove(e.getPlayer().getUniqueId());
    }
}
