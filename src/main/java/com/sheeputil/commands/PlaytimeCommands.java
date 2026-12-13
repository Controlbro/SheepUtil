package com.sheeputil.commands;

import com.sheeputil.SheepUtil;
import com.sheeputil.data.PlayerData;
import com.sheeputil.util.Cmds;
import com.sheeputil.util.Fmt;
import com.sheeputil.util.Msg;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** /playtime [player], /playtop [page] */
public class PlaytimeCommands implements CommandExecutor, TabCompleter {

    private record Entry(UUID uuid, String name, long playtime) {
    }

    private final SheepUtil plugin;
    private final Msg msg;

    public PlaytimeCommands(SheepUtil plugin) {
        this.plugin = plugin;
        this.msg = plugin.msg();
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender, @NotNull Command cmd, @NotNull String label, String @NotNull [] args) {
        if (cmd.getName().equalsIgnoreCase("playtop")) {
            top(sender, args.length > 0 ? Math.max(1, Cmds.parseInt(args[0], 1)) : 1);
            return true;
        }
        if (args.length == 0) {
            if (!(sender instanceof Player p)) {
                msg.send(sender, "playtime.usage");
                return true;
            }
            PlayerData pd = plugin.players().get(p.getUniqueId());
            long total = pd == null ? 0 : pd.playtime();
            long session = pd == null ? 0 : pd.session();
            msg.send(p, "playtime.self", "playtime", Fmt.time(total), "session", Fmt.time(session));
            return true;
        }
        if (!sender.hasPermission("sheeputil.playtime.others")) {
            msg.send(sender, "general.no-permission");
            return true;
        }
        Player online = Bukkit.getPlayerExact(args[0]);
        if (online != null && !(plugin.vanish().isVanished(online) && sender instanceof Player sp && !sp.canSee(online))) {
            PlayerData pd = plugin.players().get(online.getUniqueId());
            msg.send(sender, "playtime.other-online", "player", online.getName(),
                    "playtime", Fmt.time(pd == null ? 0 : pd.playtime()), "session", Fmt.time(pd == null ? 0 : pd.session()));
            return true;
        }
        plugin.db().async(c -> plugin.players().findByName(c, args[0]), rec -> {
            if (rec == null) {
                msg.send(sender, "general.player-never-joined", "player", args[0]);
                return;
            }
            msg.send(sender, "playtime.other-offline", "player", rec.name(), "playtime", Fmt.time(rec.playtime()),
                    "last_seen", Fmt.date(rec.lastJoin()));
        });
        return true;
    }

    private void top(CommandSender sender, int page) {
        int size = Math.max(1, plugin.getConfig().getInt("playtime.top-size", 10));
        int offset = (page - 1) * size;
        // live values for online players (their DB value may be a few minutes old)
        Map<UUID, Entry> live = new LinkedHashMap<>();
        for (Player p : Bukkit.getOnlinePlayers()) {
            PlayerData pd = plugin.players().get(p.getUniqueId());
            if (pd != null) live.put(p.getUniqueId(), new Entry(p.getUniqueId(), p.getName(), pd.playtime()));
        }
        int fetch = offset + size + live.size();
        plugin.db().async(c -> {
            List<Entry> list = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement("SELECT uuid, name, playtime FROM " + plugin.db().t("players")
                    + " ORDER BY playtime DESC LIMIT ?")) {
                ps.setInt(1, fetch);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) list.add(new Entry(UUID.fromString(rs.getString(1)), rs.getString(2), rs.getLong(3)));
                }
            }
            return list;
        }, list -> {
            Map<UUID, Entry> merged = new LinkedHashMap<>();
            for (Entry e : list) merged.put(e.uuid(), e);
            merged.putAll(live);
            List<Entry> sorted = new ArrayList<>(merged.values());
            sorted.sort((a, b) -> Long.compare(b.playtime(), a.playtime()));
            msg.send(sender, "playtime.top-header", "page", page);
            if (offset >= sorted.size()) {
                msg.send(sender, "playtime.top-empty");
                return;
            }
            for (int i = offset; i < Math.min(sorted.size(), offset + size); i++) {
                Entry e = sorted.get(i);
                msg.send(sender, "playtime.top-entry", "rank", i + 1, "player", e.name(), "playtime", Fmt.time(e.playtime()));
            }
        });
    }

    @Override
    public List<String> onTabComplete(@NotNull CommandSender sender, @NotNull Command cmd, @NotNull String label, String @NotNull [] args) {
        if (args.length == 1 && cmd.getName().equalsIgnoreCase("playtime")) return Cmds.filter(plugin.onlineNames(), args[0]);
        return List.of();
    }
}
