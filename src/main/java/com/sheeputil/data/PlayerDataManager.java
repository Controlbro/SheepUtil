package com.sheeputil.data;

import com.sheeputil.SheepUtil;
import com.sheeputil.db.Database;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;

import java.net.InetSocketAddress;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.logging.Level;

/** Loads/saves the players table: names, IPs, playtime and cached balances. */
public class PlayerDataManager implements Listener {

    private final SheepUtil plugin;
    private final Database db;
    private final Map<UUID, PlayerData> data = new ConcurrentHashMap<>();

    public PlayerDataManager(SheepUtil plugin) {
        this.plugin = plugin;
        this.db = plugin.db();
    }

    public PlayerData get(UUID uuid) {
        return data.get(uuid);
    }

    public PlayerData get(Player p) {
        return data.get(p.getUniqueId());
    }

    // ------------------------------------------------------------------ login / join / quit

    @EventHandler(priority = EventPriority.HIGH)
    public void onPreLogin(AsyncPlayerPreLoginEvent e) {
        if (e.getLoginResult() != AsyncPlayerPreLoginEvent.Result.ALLOWED) return;
        try {
            PlayerData pd = load(e.getUniqueId(), e.getName(), e.getAddress().getHostAddress());
            data.put(pd.uuid, pd);
        } catch (SQLException ex) {
            plugin.getLogger().log(Level.SEVERE, "Could not load data for " + e.getName(), ex);
            if (plugin.getConfig().getBoolean("database.deny-login-on-error", true)) {
                e.disallow(AsyncPlayerPreLoginEvent.Result.KICK_OTHER, plugin.msg().get("general.database-login-error"));
            }
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        PlayerData pd = data.get(p.getUniqueId());
        if (pd == null) {
            // Rare: data was removed by a quick relog. Load it again in the background.
            pd = new PlayerData(p.getUniqueId(), p.getName());
            data.put(pd.uuid, pd);
            final PlayerData fresh = pd;
            String ip = ip(p);
            db.async(c -> load(c, p.getUniqueId(), p.getName(), ip), loaded -> {
                fresh.copyLoaded(loaded);
                if (p.isOnline()) plugin.nicks().apply(p);
            });
        }
        pd.name = p.getName();
        pd.sessionStart = System.currentTimeMillis();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent e) {
        PlayerData pd = data.remove(e.getPlayer().getUniqueId());
        if (pd == null) return;
        long total = pd.playtime();
        db.async(c -> savePlaytime(c, pd.uuid, total));
    }

    private static String ip(Player p) {
        InetSocketAddress a = p.getAddress();
        return a == null || a.getAddress() == null ? null : a.getAddress().getHostAddress();
    }

    private PlayerData load(UUID uuid, String name, String ip) throws SQLException {
        return db.now(c -> load(c, uuid, name, ip));
    }

    private PlayerData load(Connection c, UUID uuid, String name, String ip) throws SQLException {
        long now = System.currentTimeMillis();
        String sql = db.upsert("players",
                new String[]{"uuid", "name", "ip", "first_join", "last_join", "playtime", "balance"},
                new String[]{"uuid"},
                new String[]{"name", "ip", "last_join"});
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, uuid.toString());
            ps.setString(2, name);
            ps.setString(3, ip);
            ps.setLong(4, now);
            ps.setLong(5, now);
            ps.setLong(6, 0);
            ps.setDouble(7, plugin.getConfig().getDouble("economy.starting-balance", 500));
            ps.executeUpdate();
        }
        PlayerData pd = new PlayerData(uuid, name);
        try (PreparedStatement ps = c.prepareStatement("SELECT balance, playtime FROM " + db.t("players") + " WHERE uuid=?")) {
            ps.setString(1, uuid.toString());
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    pd.balance = rs.getDouble(1);
                    pd.playtimeBase = rs.getLong(2);
                }
            }
        }
        pd.mute = plugin.punishments().findActiveMute(c, uuid);
        loadSettings(c, pd);
        return pd;
    }

    // ------------------------------------------------------------------ personal settings (nick, pvp, keepinv)

    private void loadSettings(Connection c, PlayerData pd) throws SQLException {
        pd.pvp = plugin.getConfig().getBoolean("pvp.default", false);
        pd.keepInventory = plugin.getConfig().getBoolean("keep-inventory.default", true);
        try (PreparedStatement ps = c.prepareStatement("SELECT nick, pvp, keep_inv FROM " + db.t("player_settings") + " WHERE uuid=?")) {
            ps.setString(1, pd.uuid.toString());
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    pd.nick = rs.getString(1);
                    pd.pvp = rs.getInt(2) == 1;
                    pd.keepInventory = rs.getInt(3) == 1;
                }
            }
        }
    }

    /** Saves nick / pvp / keep inventory of a cached player in the background. */
    public void saveSettings(PlayerData pd, String nickPlain) {
        String nick = pd.nick;
        boolean pvp = pd.pvp;
        boolean keep = pd.keepInventory;
        db.async(c -> {
            String sql = db.upsert("player_settings", new String[]{"uuid", "nick", "nick_plain", "pvp", "keep_inv"},
                    new String[]{"uuid"}, new String[]{"nick", "nick_plain", "pvp", "keep_inv"});
            try (PreparedStatement ps = c.prepareStatement(sql)) {
                ps.setString(1, pd.uuid.toString());
                ps.setString(2, nick);
                ps.setString(3, nick == null ? null : nickPlain);
                ps.setInt(4, pvp ? 1 : 0);
                ps.setInt(5, keep ? 1 : 0);
                ps.executeUpdate();
            }
            return null;
        });
    }

    /** Removes the nickname of a player who may be offline. Must run off the main thread. */
    public int clearNick(Connection c, UUID uuid) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("UPDATE " + db.t("player_settings")
                + " SET nick=NULL, nick_plain=NULL WHERE uuid=? AND nick IS NOT NULL")) {
            ps.setString(1, uuid.toString());
            return ps.executeUpdate();
        }
    }

    private Void savePlaytime(Connection c, UUID uuid, long total) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("UPDATE " + db.t("players") + " SET playtime=? WHERE uuid=? AND playtime<?")) {
            ps.setLong(1, total);
            ps.setString(2, uuid.toString());
            ps.setLong(3, total);
            ps.executeUpdate();
        }
        return null;
    }

    /** Called on enable so /reload-style restarts still track online players. */
    public void loadOnlinePlayers() {
        for (Player p : Bukkit.getOnlinePlayers()) {
            PlayerData pd = new PlayerData(p.getUniqueId(), p.getName());
            pd.sessionStart = System.currentTimeMillis();
            data.put(pd.uuid, pd);
            String ip = ip(p);
            db.async(c -> load(c, p.getUniqueId(), p.getName(), ip), loaded -> {
                pd.copyLoaded(loaded);
                if (p.isOnline()) plugin.nicks().apply(p);
            });
        }
    }

    /** Periodic playtime save. */
    public void saveAllAsync() {
        List<Object[]> snapshot = new ArrayList<>();
        for (Player p : Bukkit.getOnlinePlayers()) {
            PlayerData pd = data.get(p.getUniqueId());
            if (pd != null) snapshot.add(new Object[]{pd.uuid, pd.playtime()});
        }
        // forget data of logins that were cancelled by another plugin
        long cutoff = System.currentTimeMillis() - 60_000;
        data.values().removeIf(pd -> pd.sessionStart == 0 && pd.loadedAt < cutoff && Bukkit.getPlayer(pd.uuid) == null);
        if (snapshot.isEmpty()) return;
        db.async(c -> {
            for (Object[] o : snapshot) savePlaytime(c, (UUID) o[0], (Long) o[1]);
            return null;
        });
    }

    /** Blocking save used on shutdown. */
    public void saveAllNow() {
        try {
            db.now(c -> {
                for (Player p : Bukkit.getOnlinePlayers()) {
                    PlayerData pd = data.get(p.getUniqueId());
                    if (pd != null) savePlaytime(c, pd.uuid, pd.playtime());
                }
                return null;
            });
        } catch (Exception e) {
            plugin.getLogger().log(Level.WARNING, "Could not save playtime on shutdown", e);
        }
    }

    // ------------------------------------------------------------------ lookups

    public static OfflineRecord read(ResultSet rs) throws SQLException {
        return new OfflineRecord(UUID.fromString(rs.getString("uuid")), rs.getString("name"), rs.getString("ip"),
                rs.getLong("playtime"), rs.getDouble("balance"), rs.getLong("last_join"));
    }

    /** Finds a player in the database by name (case-insensitive). Must run off the main thread. */
    public OfflineRecord findByName(Connection c, String name) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT * FROM " + db.t("players")
                + " WHERE LOWER(name)=LOWER(?) ORDER BY last_join DESC LIMIT 1")) {
            ps.setString(1, name);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? read(rs) : null;
            }
        }
    }

    public OfflineRecord findByUuid(Connection c, UUID uuid) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT * FROM " + db.t("players") + " WHERE uuid=?")) {
            ps.setString(1, uuid.toString());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? read(rs) : null;
            }
        }
    }

    /**
     * Resolves a name to a player record: online players first, then the database. Callback runs on the main
     * thread with null if the player has never joined.
     */
    public void resolve(String name, Consumer<OfflineRecord> callback) {
        Player online = Bukkit.getPlayerExact(name);
        if (online != null) {
            PlayerData pd = data.get(online.getUniqueId());
            callback.accept(new OfflineRecord(online.getUniqueId(), online.getName(), ip(online),
                    pd == null ? 0 : pd.playtime(), pd == null ? 0 : pd.balance, System.currentTimeMillis()));
            return;
        }
        db.async(c -> findByName(c, name), callback, err -> callback.accept(null));
    }
}
