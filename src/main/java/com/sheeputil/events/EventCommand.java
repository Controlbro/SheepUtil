package com.sheeputil.events;

import com.sheeputil.SheepUtil;
import com.sheeputil.util.Cmds;
import com.sheeputil.util.Fmt;
import com.sheeputil.util.Msg;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * /event top | toggle | info
 * /event start <type> <targets|ANY> <duration> <name...>
 * /event preset <name>
 * /event stop | cancel
 */
public class EventCommand implements CommandExecutor, TabCompleter {

    private final SheepUtil plugin;
    private final Msg msg;
    private final EventManager events;

    public EventCommand(SheepUtil plugin) {
        this.plugin = plugin;
        this.msg = plugin.msg();
        this.events = plugin.events();
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender, @NotNull Command cmd, @NotNull String label, String @NotNull [] args) {
        String sub = args.length == 0 ? "info" : args[0].toLowerCase(Locale.ROOT);
        boolean admin = sender.hasPermission("sheeputil.event.admin");
        switch (sub) {
            case "top", "leaderboard" -> top(sender);
            case "info" -> info(sender, admin);
            case "toggle", "hide", "show" -> {
                if (!(sender instanceof Player p)) {
                    msg.send(sender, "general.players-only");
                    return true;
                }
                boolean hidden = events.toggleHidden(p.getUniqueId());
                msg.send(p, hidden ? "events.board-hidden" : "events.board-shown");
            }
            case "start" -> {
                if (!admin) {
                    msg.send(sender, "general.no-permission");
                    return true;
                }
                if (args.length < 5) {
                    msg.send(sender, "events.usage-start");
                    return true;
                }
                EventManager.Type type;
                try {
                    type = EventManager.Type.valueOf(args[1].toUpperCase(Locale.ROOT));
                } catch (IllegalArgumentException e) {
                    msg.send(sender, "events.invalid-type", "types", Arrays.toString(EventManager.Type.values()));
                    return true;
                }
                long duration = Fmt.parseDuration(args[3]);
                if (duration <= 0) {
                    msg.send(sender, "general.invalid-duration", "input", args[3]);
                    return true;
                }
                String name = String.join(" ", Arrays.copyOfRange(args, 4, args.length));
                if (name.length() > 64) name = name.substring(0, 64);
                start(sender, name, type, EventManager.parseTargets(args[2]), duration);
            }
            case "preset" -> {
                if (!admin) {
                    msg.send(sender, "general.no-permission");
                    return true;
                }
                if (args.length < 2) {
                    msg.send(sender, "events.usage-preset", "presets", String.join(", ", presets()));
                    return true;
                }
                ConfigurationSection s = plugin.getConfig().getConfigurationSection("events.presets." + args[1]);
                if (s == null) {
                    msg.send(sender, "events.unknown-preset", "presets", String.join(", ", presets()));
                    return true;
                }
                EventManager.Type type;
                try {
                    type = EventManager.Type.valueOf(s.getString("type", "MINE").toUpperCase(Locale.ROOT));
                } catch (IllegalArgumentException e) {
                    msg.send(sender, "events.invalid-type", "types", Arrays.toString(EventManager.Type.values()));
                    return true;
                }
                long duration = Fmt.parseDuration(s.getString("duration", "1h"));
                if (duration <= 0) duration = 3_600_000L;
                start(sender, s.getString("name", args[1]), type,
                        EventManager.parseTargets(String.join(",", s.getStringList("targets"))), duration);
            }
            case "stop", "end" -> {
                if (!admin) {
                    msg.send(sender, "general.no-permission");
                    return true;
                }
                if (!events.end(true)) msg.send(sender, "events.none-running");
            }
            case "cancel" -> {
                if (!admin) {
                    msg.send(sender, "general.no-permission");
                    return true;
                }
                if (!events.end(false)) msg.send(sender, "events.none-running");
            }
            default -> msg.send(sender, admin ? "events.help-admin" : "events.help");
        }
        return true;
    }

    private void start(CommandSender sender, String name, EventManager.Type type, Set<String> targets, long duration) {
        if (!events.start(name, type, targets, duration)) {
            msg.send(sender, "events.already-running");
        }
    }

    private List<String> presets() {
        ConfigurationSection s = plugin.getConfig().getConfigurationSection("events.presets");
        return s == null ? List.of() : new ArrayList<>(s.getKeys(false));
    }

    private void info(CommandSender sender, boolean admin) {
        EventManager.ActiveEvent ev = events.active();
        if (ev == null) {
            msg.send(sender, admin ? "events.none-running-admin" : "events.none-running");
            return;
        }
        msg.send(sender, "events.info", "event", ev.name, "type", ev.type.name(), "targets", ev.targetsText(),
                "time_left", Fmt.time(ev.end - System.currentTimeMillis()), "participants", ev.scores.size());
        if (sender instanceof Player p) {
            int rank = ev.rank(p.getUniqueId());
            msg.send(p, "events.your-score", "score", Fmt.number(ev.score(p.getUniqueId())), "rank", rank <= 0 ? "-" : rank);
        }
    }

    private void top(CommandSender sender) {
        EventManager.ActiveEvent ev = events.active();
        if (ev == null) {
            msg.send(sender, "events.none-running");
            return;
        }
        msg.send(sender, "events.top-header", "event", ev.name, "time_left", Fmt.time(ev.end - System.currentTimeMillis()));
        List<Map.Entry<UUID, Long>> sorted = ev.sorted();
        if (sorted.isEmpty()) msg.send(sender, "events.top-empty");
        for (int i = 0; i < Math.min(10, sorted.size()); i++) {
            Map.Entry<UUID, Long> e = sorted.get(i);
            msg.send(sender, "events.top-entry", "rank", i + 1, "player", ev.name(e.getKey()), "score", Fmt.number(e.getValue()));
        }
    }

    @Override
    public List<String> onTabComplete(@NotNull CommandSender sender, @NotNull Command cmd, @NotNull String label, String @NotNull [] args) {
        boolean admin = sender.hasPermission("sheeputil.event.admin");
        if (args.length == 1) {
            List<String> subs = new ArrayList<>(List.of("top", "info", "toggle"));
            if (admin) subs.addAll(List.of("start", "preset", "stop", "cancel"));
            return Cmds.filter(subs, args[0]);
        }
        if (!admin) return List.of();
        if (args[0].equalsIgnoreCase("preset") && args.length == 2) return Cmds.filter(presets(), args[1]);
        if (args[0].equalsIgnoreCase("start")) {
            if (args.length == 2) return Cmds.filter(Arrays.stream(EventManager.Type.values()).map(Enum::name).toList(), args[1]);
            if (args.length == 3) return Cmds.filter(List.of("ANY", "STONE", "ANIMALS", "MONSTERS", "DIAMOND_ORE", "COW"), args[2]);
            if (args.length == 4) return Cmds.filter(List.of("30m", "1h", "2h", "1d"), args[3]);
        }
        return List.of();
    }
}
