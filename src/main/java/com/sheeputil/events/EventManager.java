package com.sheeputil.events;

import com.sheeputil.SheepUtil;
import com.sheeputil.db.Database;
import com.sheeputil.util.Fmt;
import com.sheeputil.util.Msg;
import org.bukkit.Bukkit;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;

/** Timed competitions shown on the scoreboard (most stone mined, most animals killed, ...). */
public class EventManager {

    public enum Type { MINE, PLACE, KILL, FISH, PLAYERKILL }

    public static class ActiveEvent {
        public volatile int id;
        public final String name;
        public final Type type;
        public final Set<String> targets;
        public final long start;
        public final long end;
        final Map<UUID, Long> scores = new ConcurrentHashMap<>();
        final Map<UUID, String> names = new ConcurrentHashMap<>();
        final Set<UUID> dirty = ConcurrentHashMap.newKeySet();
        private volatile List<Map.Entry<UUID, Long>> sortedCache = List.of();
        private volatile long sortedAt;

        ActiveEvent(int id, String name, Type type, Set<String> targets, long start, long end) {
            this.id = id;
            this.name = name;
            this.type = type;
            this.targets = targets;
            this.start = start;
            this.end = end;
        }

        public long score(UUID uuid) {
            return scores.getOrDefault(uuid, 0L);
        }

        public String name(UUID uuid) {
            return names.getOrDefault(uuid, "?");
        }

        /** Sorted leaderboard, cached for one second. */
        public List<Map.Entry<UUID, Long>> sorted() {
            long now = System.currentTimeMillis();
            if (now - sortedAt > 1000) {
                List<Map.Entry<UUID, Long>> list = new ArrayList<>(scores.entrySet().stream().map(x -> Map.entry(x.getKey(), x.getValue())).toList());
                list.sort((a, b) -> Long.compare(b.getValue(), a.getValue()));
                sortedCache = Collections.unmodifiableList(list);
                sortedAt = now;
            }
            return sortedCache;
        }

        public int rank(UUID uuid) {
            if (!scores.containsKey(uuid)) return 0;
            List<Map.Entry<UUID, Long>> s = sorted();
            for (int i = 0; i < s.size(); i++) if (s.get(i).getKey().equals(uuid)) return i + 1;
            return 0;
        }

        public String targetsText() {
            return targets.isEmpty() ? "ANY" : String.join(", ", targets);
        }
    }

    private final SheepUtil plugin;
    private final Database db;
    private final Msg msg;
    private volatile ActiveEvent active;
    private final Set<UUID> hidden = ConcurrentHashMap.newKeySet();
    private final Set<Long> placedBlocks = ConcurrentHashMap.newKeySet();
    private int seconds;

    public EventManager(SheepUtil plugin) {
        this.plugin = plugin;
        this.db = plugin.db();
        this.msg = plugin.msg();
    }

    public ActiveEvent active() {
        ActiveEvent a = active;
        return a != null && a.id > 0 ? a : null;
    }

    public boolean isHidden(UUID uuid) {
        return hidden.contains(uuid);
    }

    public boolean toggleHidden(UUID uuid) {
        if (!hidden.remove(uuid)) {
            hidden.add(uuid);
            return true;
        }
        return false;
    }

    // ------------------------------------------------------------------ lifecycle

    public void load() {
        db.async(c -> {
            ActiveEvent ev = null;
            try (PreparedStatement ps = c.prepareStatement("SELECT * FROM " + db.t("events")
                    + " WHERE active=1 ORDER BY id DESC LIMIT 1"); ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    Type type;
                    try {
                        type = Type.valueOf(rs.getString("type"));
                    } catch (IllegalArgumentException e) {
                        type = Type.MINE;
                    }
                    ev = new ActiveEvent(rs.getInt("id"), rs.getString("name"), type,
                            parseTargets(rs.getString("targets")), rs.getLong("start_time"), rs.getLong("end_time"));
                }
            }
            if (ev != null) {
                try (PreparedStatement ps = c.prepareStatement("SELECT uuid, name, score FROM " + db.t("event_scores")
                        + " WHERE event_id=?")) {
                    ps.setInt(1, ev.id);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            UUID u = UUID.fromString(rs.getString(1));
                            ev.names.put(u, rs.getString(2));
                            ev.scores.put(u, rs.getLong(3));
                        }
                    }
                }
            }
            return ev;
        }, ev -> {
            if (ev != null) {
                active = ev;
                plugin.getLogger().info("Resumed event '" + ev.name + "'.");
            }
        });
    }

    public static Set<String> parseTargets(String s) {
        Set<String> out = new LinkedHashSet<>();
        if (s == null) return out;
        for (String part : s.split("[,\\s]+")) {
            String t = part.trim().toUpperCase(Locale.ROOT);
            if (!t.isEmpty() && !t.equals("ANY")) out.add(t.startsWith("MINECRAFT:") ? t.substring(10) : t);
        }
        return out;
    }

    public boolean start(String name, Type type, Set<String> targets, long durationMs) {
        if (active != null) return false;
        long now = System.currentTimeMillis();
        ActiveEvent ev = new ActiveEvent(0, name, type, targets, now, now + durationMs);
        active = ev;
        placedBlocks.clear();
        db.async(c -> {
            try (PreparedStatement ps = c.prepareStatement("INSERT INTO " + db.t("events")
                    + " (name, type, targets, start_time, end_time, active) VALUES (?,?,?,?,?,1)", Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, name);
                ps.setString(2, type.name());
                ps.setString(3, String.join(",", targets));
                ps.setLong(4, ev.start);
                ps.setLong(5, ev.end);
                ps.executeUpdate();
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    return keys.next() ? keys.getInt(1) : -1;
                }
            }
        }, id -> {
            ev.id = id;
            msg.broadcast("events.started", "event", name, "type", type.name(), "targets", ev.targetsText(),
                    "duration", Fmt.time(durationMs));
        }, err -> {
            active = null;
            plugin.getLogger().warning("Could not start event: " + err.getMessage());
        });
        return true;
    }

    public void tick() {
        ActiveEvent ev = active();
        if (ev == null) return;
        if (System.currentTimeMillis() >= ev.end) {
            end(true);
            return;
        }
        if (++seconds % 30 == 0) flush(ev, false);
    }

    /** Ends the running event. rewards=false cancels it without prizes. */
    public boolean end(boolean rewards) {
        ActiveEvent ev = active();
        if (ev == null) return false;
        active = null;
        placedBlocks.clear();
        flush(ev, true);
        if (!rewards) {
            msg.broadcast("events.cancelled", "event", ev.name);
            return true;
        }
        List<Map.Entry<UUID, Long>> top = new ArrayList<>(ev.scores.entrySet());
        top.sort((a, b) -> Long.compare(b.getValue(), a.getValue()));
        msg.broadcast("events.ended", "event", ev.name);
        if (top.isEmpty()) {
            msg.broadcast("events.no-winners");
            return true;
        }
        ConfigurationSection rewardsSec = plugin.getConfig().getConfigurationSection("events.rewards");
        for (int i = 0; i < Math.min(top.size(), 10); i++) {
            Map.Entry<UUID, Long> e = top.get(i);
            int place = i + 1;
            String player = ev.name(e.getKey());
            double money = 0;
            ConfigurationSection r = rewardsSec == null ? null : rewardsSec.getConfigurationSection(String.valueOf(place));
            if (r != null) {
                money = r.getDouble("money", 0);
                for (String command : r.getStringList("commands")) {
                    Bukkit.dispatchCommand(Bukkit.getConsoleSender(), command.replace("{player}", player));
                }
            }
            if (money > 0) plugin.economy().deposit(e.getKey(), money, ok -> {
            });
            if (place <= 3 || r != null) {
                msg.broadcast(money > 0 ? "events.winner-money" : "events.winner", "rank", place, "player", player,
                        "score", Fmt.number(e.getValue()), "reward", Fmt.money(money));
            }
        }
        return true;
    }

    private void flush(ActiveEvent ev, boolean finish) {
        if (ev.id <= 0) return;
        Map<UUID, Long> changed = new HashMap<>();
        for (UUID u : new ArrayList<>(ev.dirty)) {
            ev.dirty.remove(u);
            changed.put(u, ev.score(u));
        }
        Map<UUID, String> names = new HashMap<>(ev.names);
        db.async(c -> {
            writeScores(c, ev.id, changed, names);
            if (finish) {
                try (PreparedStatement ps = c.prepareStatement("UPDATE " + db.t("events") + " SET active=0 WHERE id=?")) {
                    ps.setInt(1, ev.id);
                    ps.executeUpdate();
                }
            }
            return null;
        });
    }

    private void writeScores(Connection c, int eventId, Map<UUID, Long> changed, Map<UUID, String> names) throws SQLException {
        if (changed.isEmpty()) return;
        try (PreparedStatement ps = c.prepareStatement(db.upsert("event_scores",
                new String[]{"event_id", "uuid", "name", "score"}, new String[]{"event_id", "uuid"},
                new String[]{"name", "score"}))) {
            for (Map.Entry<UUID, Long> e : changed.entrySet()) {
                ps.setInt(1, eventId);
                ps.setString(2, e.getKey().toString());
                String n = names.getOrDefault(e.getKey(), "?");
                ps.setString(3, n.length() > 16 ? n.substring(0, 16) : n);
                ps.setLong(4, e.getValue());
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    /** Blocking save on shutdown. */
    public void saveNow() {
        ActiveEvent ev = active();
        if (ev == null) return;
        Map<UUID, Long> all = new HashMap<>(ev.scores);
        try {
            db.now(c -> {
                writeScores(c, ev.id, all, ev.names);
                return null;
            });
        } catch (Exception e) {
            plugin.getLogger().log(Level.WARNING, "Could not save event scores", e);
        }
    }

    // ------------------------------------------------------------------ scoring

    public boolean matches(Type type, String key) {
        ActiveEvent ev = active();
        if (ev == null || ev.type != type || System.currentTimeMillis() >= ev.end) return false;
        return ev.targets.isEmpty() || ev.targets.contains(key.toUpperCase(Locale.ROOT));
    }

    public boolean isRunning(Type type) {
        ActiveEvent ev = active();
        return ev != null && ev.type == type && System.currentTimeMillis() < ev.end;
    }

    public Set<String> targets() {
        ActiveEvent ev = active();
        return ev == null ? Set.of() : ev.targets;
    }

    public void addScore(Player p, long amount) {
        ActiveEvent ev = active();
        if (ev == null) return;
        if (plugin.getConfig().getBoolean("events.ignore-creative", true)
                && p.getGameMode() == org.bukkit.GameMode.CREATIVE) return;
        ev.names.put(p.getUniqueId(), p.getName());
        ev.scores.merge(p.getUniqueId(), amount, Long::sum);
        ev.dirty.add(p.getUniqueId());
    }

    public boolean trackPlaced() {
        return plugin.getConfig().getBoolean("events.ignore-placed-blocks", true) && isRunning(Type.MINE);
    }

    public void markPlaced(long key) {
        if (placedBlocks.size() < 2_000_000) placedBlocks.add(key);
    }

    public boolean consumePlaced(long key) {
        return placedBlocks.remove(key);
    }
}
