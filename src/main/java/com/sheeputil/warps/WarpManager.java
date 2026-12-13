package com.sheeputil.warps;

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
import org.jetbrains.annotations.NotNull;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/** /warp, /warps, /setwarp, /delwarp, /spawn (= the warp named in warps.spawn-warp) */
public class WarpManager implements CommandExecutor, TabCompleter {

    public record Warp(String name, String world, double x, double y, double z, float yaw, float pitch) {
        public Location location() {
            World w = Bukkit.getWorld(world);
            return w == null ? null : new Location(w, x, y, z, yaw, pitch);
        }
    }

    private final SheepUtil plugin;
    private final Database db;
    private final Msg msg;
    /** Only touched on the main thread. */
    private final Map<String, Warp> warps = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    private boolean loaded;

    public WarpManager(SheepUtil plugin) {
        this.plugin = plugin;
        this.db = plugin.db();
        this.msg = plugin.msg();
    }

    public void load() {
        db.async(c -> {
            Map<String, Warp> out = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
            try (PreparedStatement ps = c.prepareStatement("SELECT * FROM " + db.t("warps"));
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Warp w = new Warp(rs.getString("name"), rs.getString("world"), rs.getDouble("x"), rs.getDouble("y"),
                            rs.getDouble("z"), rs.getFloat("yaw"), rs.getFloat("pitch"));
                    out.put(w.name(), w);
                }
            }
            return out;
        }, out -> {
            warps.clear();
            warps.putAll(out);
            loaded = true;
        });
    }

    private boolean canUse(Player p, String name) {
        if (!plugin.getConfig().getBoolean("warps.per-warp-permissions", false)) return true;
        return p.hasPermission("sheeputil.warp.all") || p.hasPermission("sheeputil.warp." + name.toLowerCase(Locale.ROOT));
    }

    private String spawnName() {
        return plugin.getConfig().getString("warps.spawn-warp", "spawn");
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender, @NotNull Command cmd, @NotNull String label, String @NotNull [] args) {
        if (!(sender instanceof Player p)) {
            msg.send(sender, "general.players-only");
            return true;
        }
        if (!loaded) {
            msg.send(p, "general.still-loading");
            return true;
        }
        switch (cmd.getName().toLowerCase(Locale.ROOT)) {
            case "warp" -> {
                if (args.length == 0) list(p);
                else warp(p, args[0]);
            }
            case "warps" -> list(p);
            case "spawn" -> spawn(p);
            case "setwarp" -> {
                if (args.length == 0) msg.send(p, "warps.usage-set");
                else setWarp(p, args[0]);
            }
            case "delwarp" -> {
                if (args.length == 0) msg.send(p, "warps.usage-delete");
                else delWarp(p, args[0]);
            }
            default -> {
                return false;
            }
        }
        return true;
    }

    private void warp(Player p, String name) {
        Warp w = warps.get(name);
        if (w == null || !canUse(p, w.name())) {
            msg.send(p, "warps.not-found", "warp", name);
            return;
        }
        Location loc = w.location();
        if (loc == null) {
            msg.send(p, "warps.world-missing", "warp", w.name());
            return;
        }
        plugin.teleports().teleport(p, loc, () -> msg.send(p, "warps.teleported", "warp", w.name()));
    }

    private void spawn(Player p) {
        Warp w = warps.get(spawnName());
        Location loc = w == null ? null : w.location();
        if (loc == null) {
            // no spawn warp yet: use the main world's spawn point
            World main = Bukkit.getWorlds().get(0);
            loc = main.getSpawnLocation().add(0.5, 0, 0.5);
        }
        plugin.teleports().teleport(p, loc, () -> msg.send(p, "warps.spawn"));
    }

    private void setWarp(Player p, String name) {
        if (!name.matches("[A-Za-z0-9_-]{1,32}")) {
            msg.send(p, "warps.invalid-name");
            return;
        }
        Warp old = warps.get(name);
        if (old != null) name = old.name(); // keep the original spelling
        Location l = p.getLocation();
        Warp w = new Warp(name, l.getWorld().getName(), l.getX(), l.getY(), l.getZ(), l.getYaw(), l.getPitch());
        warps.put(name, w);
        db.async(c -> {
            try (PreparedStatement ps = c.prepareStatement(db.upsert("warps",
                    new String[]{"name", "world", "x", "y", "z", "yaw", "pitch"},
                    new String[]{"name"},
                    new String[]{"world", "x", "y", "z", "yaw", "pitch"}))) {
                ps.setString(1, w.name());
                ps.setString(2, w.world());
                ps.setDouble(3, w.x());
                ps.setDouble(4, w.y());
                ps.setDouble(5, w.z());
                ps.setFloat(6, w.yaw());
                ps.setFloat(7, w.pitch());
                return ps.executeUpdate();
            }
        });
        msg.send(p, old == null ? "warps.set" : "warps.moved", "warp", name);
        if (name.equalsIgnoreCase(spawnName())) msg.send(p, "warps.spawn-set");
    }

    private void delWarp(Player p, String name) {
        Warp w = warps.remove(name);
        if (w == null) {
            msg.send(p, "warps.not-found", "warp", name);
            return;
        }
        db.async(c -> {
            try (PreparedStatement ps = c.prepareStatement("DELETE FROM " + db.t("warps") + " WHERE name=?")) {
                ps.setString(1, w.name());
                return ps.executeUpdate();
            }
        });
        msg.send(p, "warps.deleted", "warp", w.name());
    }

    private List<String> visible(Player p) {
        List<String> names = new ArrayList<>();
        for (String n : warps.keySet()) if (canUse(p, n)) names.add(n);
        return names;
    }

    private void list(Player p) {
        List<String> names = visible(p);
        if (names.isEmpty()) {
            msg.send(p, "warps.none");
            return;
        }
        List<Component> entries = new ArrayList<>();
        for (String n : names) entries.add(msg.get("warps.list-entry", "warp", n, "world", warps.get(n).world()));
        p.sendMessage(msg.get("warps.list-header", "count", names.size())
                .append(Component.join(JoinConfiguration.separator(msg.get("warps.list-separator")), entries)));
    }

    @Override
    public List<String> onTabComplete(@NotNull CommandSender sender, @NotNull Command cmd, @NotNull String label, String @NotNull [] args) {
        if (!(sender instanceof Player p) || args.length != 1) return List.of();
        return switch (cmd.getName().toLowerCase(Locale.ROOT)) {
            case "warp" -> Cmds.filter(visible(p), args[0]);
            case "delwarp", "setwarp" -> Cmds.filter(new ArrayList<>(warps.keySet()), args[0]);
            default -> List.of();
        };
    }
}
