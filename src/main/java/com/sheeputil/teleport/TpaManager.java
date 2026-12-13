package com.sheeputil.teleport;

import com.sheeputil.SheepUtil;
import com.sheeputil.util.Cmds;
import com.sheeputil.util.Msg;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/** /tpa, /tpahere, /tpaccept, /tpdeny, /tpacancel */
public class TpaManager implements Listener, CommandExecutor, TabCompleter {

    private record Request(UUID from, UUID to, boolean here, long created) {
    }

    private final SheepUtil plugin;
    private final Msg msg;
    /** target -> (sender -> request) */
    private final Map<UUID, LinkedHashMap<UUID, Request>> requests = new HashMap<>();
    private final Map<UUID, Long> cooldowns = new HashMap<>();

    public TpaManager(SheepUtil plugin) {
        this.plugin = plugin;
        this.msg = plugin.msg();
    }

    private long expireMs() {
        return plugin.getConfig().getLong("tpa.expire-seconds", 60) * 1000L;
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender, @NotNull Command cmd, @NotNull String label, String @NotNull [] args) {
        if (!(sender instanceof Player p)) {
            msg.send(sender, "general.players-only");
            return true;
        }
        switch (cmd.getName().toLowerCase(Locale.ROOT)) {
            case "tpa" -> request(p, args, false);
            case "tpahere" -> request(p, args, true);
            case "tpaccept" -> respond(p, args, true);
            case "tpdeny" -> respond(p, args, false);
            case "tpacancel" -> cancelOutgoing(p);
            default -> {
                return false;
            }
        }
        return true;
    }

    private Player findVisible(Player viewer, String name) {
        Player t = Bukkit.getPlayerExact(name);
        if (t == null) t = Bukkit.getPlayer(name);
        if (t == null || (plugin.vanish().isVanished(t) && !viewer.canSee(t))) return null;
        return t;
    }

    private void request(Player p, String[] args, boolean here) {
        if (args.length == 0) {
            msg.send(p, here ? "tpa.usage-here" : "tpa.usage");
            return;
        }
        Player target = findVisible(p, args[0]);
        if (target == null) {
            msg.send(p, "general.player-not-online", "player", args[0]);
            return;
        }
        if (target.equals(p)) {
            msg.send(p, "tpa.self");
            return;
        }
        long cd = plugin.getConfig().getLong("tpa.cooldown-seconds", 10) * 1000L;
        Long last = cooldowns.get(p.getUniqueId());
        if (last != null && System.currentTimeMillis() - last < cd && !p.hasPermission("sheeputil.teleport.bypass")) {
            msg.send(p, "tpa.cooldown", "seconds", (cd - (System.currentTimeMillis() - last)) / 1000 + 1);
            return;
        }
        cooldowns.put(p.getUniqueId(), System.currentTimeMillis());
        LinkedHashMap<UUID, Request> map = requests.computeIfAbsent(target.getUniqueId(), k -> new LinkedHashMap<>());
        map.remove(p.getUniqueId());
        map.put(p.getUniqueId(), new Request(p.getUniqueId(), target.getUniqueId(), here, System.currentTimeMillis()));
        long secs = expireMs() / 1000;
        msg.send(p, "tpa.sent", "player", target.getName(), "seconds", secs);
        msg.send(target, here ? "tpa.received-here" : "tpa.received", "player", p.getName(), "seconds", secs);
    }

    private Request pick(Player p, String[] args) {
        LinkedHashMap<UUID, Request> map = requests.get(p.getUniqueId());
        if (map == null || map.isEmpty()) return null;
        if (args.length > 0) {
            Player from = Bukkit.getPlayerExact(args[0]);
            return from == null ? null : map.remove(from.getUniqueId());
        }
        Request latest = null;
        for (Request r : map.values()) latest = r;
        if (latest != null) map.remove(latest.from());
        return latest;
    }

    private void respond(Player p, String[] args, boolean accept) {
        Request r = pick(p, args);
        if (r == null || System.currentTimeMillis() - r.created() > expireMs()) {
            msg.send(p, "tpa.no-request");
            return;
        }
        Player from = Bukkit.getPlayer(r.from());
        if (from == null) {
            msg.send(p, "tpa.no-request");
            return;
        }
        if (!accept) {
            msg.send(p, "tpa.denied", "player", from.getName());
            msg.send(from, "tpa.denied-other", "player", p.getName());
            return;
        }
        msg.send(p, "tpa.accepted", "player", from.getName());
        msg.send(from, "tpa.accepted-other", "player", p.getName());
        Player mover = r.here() ? p : from;
        Player destination = r.here() ? from : p;
        UUID destId = destination.getUniqueId();
        plugin.teleports().teleport(mover, () -> {
            Player d = Bukkit.getPlayer(destId);
            return d == null ? null : d.getLocation();
        }, () -> msg.send(mover, "tpa.teleported", "player", destination.getName()));
    }

    private void cancelOutgoing(Player p) {
        int removed = 0;
        for (Map<UUID, Request> map : requests.values()) {
            if (map.remove(p.getUniqueId()) != null) removed++;
        }
        msg.send(p, removed > 0 ? "tpa.cancelled" : "tpa.no-outgoing");
    }

    /** Expires old requests. */
    public void tick() {
        long now = System.currentTimeMillis();
        long exp = expireMs();
        for (Iterator<Map.Entry<UUID, LinkedHashMap<UUID, Request>>> it = requests.entrySet().iterator(); it.hasNext(); ) {
            LinkedHashMap<UUID, Request> map = it.next().getValue();
            map.values().removeIf(r -> {
                if (now - r.created() <= exp) return false;
                Player from = Bukkit.getPlayer(r.from());
                Player to = Bukkit.getPlayer(r.to());
                if (from != null) msg.send(from, "tpa.expired", "player", to == null ? "?" : to.getName());
                return true;
            });
            if (map.isEmpty()) it.remove();
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        UUID id = e.getPlayer().getUniqueId();
        requests.remove(id);
        requests.values().forEach(m -> m.remove(id));
        cooldowns.remove(id);
    }

    @Override
    public List<String> onTabComplete(@NotNull CommandSender sender, @NotNull Command cmd, @NotNull String label, String @NotNull [] args) {
        if (args.length != 1) return List.of();
        String name = cmd.getName().toLowerCase(Locale.ROOT);
        if ((name.equals("tpaccept") || name.equals("tpdeny")) && sender instanceof Player p) {
            List<String> names = new ArrayList<>();
            Map<UUID, Request> map = requests.get(p.getUniqueId());
            if (map != null) for (UUID u : map.keySet()) {
                Player from = Bukkit.getPlayer(u);
                if (from != null) names.add(from.getName());
            }
            return Cmds.filter(names, args[0]);
        }
        if (name.equals("tpacancel")) return List.of();
        return Cmds.filter(plugin.onlineNames(), args[0]);
    }
}
