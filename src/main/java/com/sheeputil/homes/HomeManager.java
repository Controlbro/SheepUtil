package com.sheeputil.homes;

import com.sheeputil.SheepUtil;
import com.sheeputil.db.Database;
import com.sheeputil.util.Cmds;
import com.sheeputil.util.Msg;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.JoinConfiguration;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.permissions.PermissionAttachmentInfo;
import org.jetbrains.annotations.NotNull;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** /home, /sethome, /delhome, /homes */
public class HomeManager implements Listener, CommandExecutor, TabCompleter {

    public record Home(String name, String world, double x, double y, double z, float yaw, float pitch) {
        Location location() {
            World w = Bukkit.getWorld(world);
            return w == null ? null : new Location(w, x, y, z, yaw, pitch);
        }
    }

    private final SheepUtil plugin;
    private final Database db;
    private final Msg msg;
    private final Map<UUID, Map<String, Home>> cache = new ConcurrentHashMap<>();

    public HomeManager(SheepUtil plugin) {
        this.plugin = plugin;
        this.db = plugin.db();
        this.msg = plugin.msg();
    }

    private Map<String, Home> load(Connection c, UUID uuid) throws SQLException {
        Map<String, Home> homes = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        try (PreparedStatement ps = c.prepareStatement("SELECT * FROM " + db.t("homes") + " WHERE uuid=?")) {
            ps.setString(1, uuid.toString());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Home h = new Home(rs.getString("name"), rs.getString("world"), rs.getDouble("x"), rs.getDouble("y"),
                            rs.getDouble("z"), rs.getFloat("yaw"), rs.getFloat("pitch"));
                    homes.put(h.name(), h);
                }
            }
        }
        return homes;
    }

    private void loadInto(UUID uuid) {
        db.async(c -> load(c, uuid), homes -> {
            if (Bukkit.getPlayer(uuid) != null) cache.put(uuid, homes);
        });
    }

    public void loadOnlinePlayers() {
        Bukkit.getOnlinePlayers().forEach(p -> loadInto(p.getUniqueId()));
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        loadInto(e.getPlayer().getUniqueId());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        cache.remove(e.getPlayer().getUniqueId());
    }

    public int limit(Player p) {
        if (p.hasPermission("sheeputil.homes.unlimited")) return Integer.MAX_VALUE;
        int max = plugin.getConfig().getInt("homes.default-limit", 3);
        for (PermissionAttachmentInfo info : p.getEffectivePermissions()) {
            String perm = info.getPermission().toLowerCase(Locale.ROOT);
            if (info.getValue() && perm.startsWith("sheeputil.homes.")) {
                int n = Cmds.parseInt(perm.substring("sheeputil.homes.".length()), -1);
                if (n > max) max = n;
            }
        }
        return max;
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender, @NotNull Command cmd, @NotNull String label, String @NotNull [] args) {
        if (!(sender instanceof Player p)) {
            msg.send(sender, "general.players-only");
            return true;
        }
        Map<String, Home> homes = cache.get(p.getUniqueId());
        if (homes == null) {
            msg.send(p, "general.still-loading");
            return true;
        }
        switch (cmd.getName().toLowerCase(Locale.ROOT)) {
            case "sethome" -> setHome(p, homes, args.length > 0 ? args[0] : "home");
            case "home" -> home(p, homes, args.length > 0 ? args[0] : null);
            case "delhome" -> {
                if (args.length == 0) msg.send(p, "homes.usage-delhome");
                else delHome(p, homes, args[0]);
            }
            case "homes" -> list(p, homes);
            default -> {
                return false;
            }
        }
        return true;
    }

    private void setHome(Player p, Map<String, Home> homes, String name) {
        if (!name.matches("[A-Za-z0-9_-]{1,16}")) {
            msg.send(p, "homes.invalid-name");
            return;
        }
        int limit = limit(p);
        if (!homes.containsKey(name) && homes.size() >= limit) {
            msg.send(p, "homes.limit", "limit", limit);
            return;
        }
        Location l = p.getLocation();
        Home h = new Home(name, l.getWorld().getName(), l.getX(), l.getY(), l.getZ(), l.getYaw(), l.getPitch());
        homes.put(name, h);
        UUID uuid = p.getUniqueId();
        db.async(c -> {
            try (PreparedStatement ps = c.prepareStatement(db.upsert("homes",
                    new String[]{"uuid", "name", "world", "x", "y", "z", "yaw", "pitch"},
                    new String[]{"uuid", "name"},
                    new String[]{"world", "x", "y", "z", "yaw", "pitch"}))) {
                ps.setString(1, uuid.toString());
                ps.setString(2, h.name());
                ps.setString(3, h.world());
                ps.setDouble(4, h.x());
                ps.setDouble(5, h.y());
                ps.setDouble(6, h.z());
                ps.setFloat(7, h.yaw());
                ps.setFloat(8, h.pitch());
                return ps.executeUpdate();
            }
        });
        msg.send(p, "homes.set", "home", name, "count", homes.size(), "limit", limit == Integer.MAX_VALUE ? "∞" : limit);
    }

    private void home(Player p, Map<String, Home> homes, String name) {
        if (homes.isEmpty()) {
            msg.send(p, "homes.none");
            return;
        }
        Home h;
        if (name == null) {
            if (homes.size() == 1) h = homes.values().iterator().next();
            else h = homes.get("home");
            if (h == null) {
                list(p, homes);
                return;
            }
        } else {
            h = homes.get(name);
            if (h == null) {
                msg.send(p, "homes.not-found", "home", name);
                return;
            }
        }
        Location loc = h.location();
        if (loc == null) {
            msg.send(p, "homes.world-missing", "home", h.name());
            return;
        }
        final Home target = h;
        plugin.teleports().teleport(p, loc, () -> msg.send(p, "homes.teleported", "home", target.name()));
    }

    private void delHome(Player p, Map<String, Home> homes, String name) {
        Home h = homes.remove(name);
        if (h == null) {
            msg.send(p, "homes.not-found", "home", name);
            return;
        }
        UUID uuid = p.getUniqueId();
        db.async(c -> {
            try (PreparedStatement ps = c.prepareStatement("DELETE FROM " + db.t("homes") + " WHERE uuid=? AND name=?")) {
                ps.setString(1, uuid.toString());
                ps.setString(2, h.name());
                return ps.executeUpdate();
            }
        });
        msg.send(p, "homes.deleted", "home", h.name());
    }

    private void list(Player p, Map<String, Home> homes) {
        if (homes.isEmpty()) {
            msg.send(p, "homes.none");
            return;
        }
        int limit = limit(p);
        List<Component> entries = new ArrayList<>();
        for (Home h : homes.values()) entries.add(msg.get("homes.list-entry", "home", h.name(), "world", h.world()));
        p.sendMessage(msg.get("homes.list-header", "count", homes.size(), "limit", limit == Integer.MAX_VALUE ? "∞" : limit)
                .append(Component.join(JoinConfiguration.separator(msg.get("homes.list-separator")), entries)));
    }

    @Override
    public List<String> onTabComplete(@NotNull CommandSender sender, @NotNull Command cmd, @NotNull String label, String @NotNull [] args) {
        if (!(sender instanceof Player p) || args.length != 1) return List.of();
        String name = cmd.getName().toLowerCase(Locale.ROOT);
        if (!name.equals("home") && !name.equals("delhome")) return List.of();
        Map<String, Home> homes = cache.get(p.getUniqueId());
        return homes == null ? List.of() : Cmds.filter(new ArrayList<>(homes.keySet()), args[0]);
    }
}
