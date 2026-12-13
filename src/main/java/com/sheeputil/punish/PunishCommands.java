package com.sheeputil.punish;

import com.sheeputil.SheepUtil;
import com.sheeputil.data.OfflineRecord;
import com.sheeputil.data.PlayerData;
import com.sheeputil.util.Fmt;
import com.sheeputil.util.Msg;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;

import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.regex.Pattern;

public class PunishCommands implements CommandExecutor, TabCompleter {

    private static final Pattern IPV4 = Pattern.compile("^((25[0-5]|2[0-4]\\d|1?\\d?\\d)\\.){3}(25[0-5]|2[0-4]\\d|1?\\d?\\d)$");

    private final SheepUtil plugin;
    private final Msg msg;
    private final PunishmentManager manager;

    public PunishCommands(SheepUtil plugin) {
        this.plugin = plugin;
        this.msg = plugin.msg();
        this.manager = plugin.punishments();
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender, @NotNull Command cmd, @NotNull String label, String @NotNull [] args) {
        List<String> a = new ArrayList<>(Arrays.asList(args));
        boolean silent = a.removeIf(s -> s.equalsIgnoreCase("-s"));
        String name = cmd.getName().toLowerCase(Locale.ROOT);
        switch (name) {
            case "ban" -> punish(sender, a, Punishment.Type.BAN, silent);
            case "tempban" -> punish(sender, a, Punishment.Type.TEMPBAN, silent);
            case "mute" -> punish(sender, a, Punishment.Type.MUTE, silent);
            case "tempmute" -> punish(sender, a, Punishment.Type.TEMPMUTE, silent);
            case "warn" -> punish(sender, a, Punishment.Type.WARN, silent);
            case "kick" -> punish(sender, a, Punishment.Type.KICK, silent);
            case "ipban" -> punish(sender, a, Punishment.Type.IPBAN, silent);
            case "tempipban" -> punish(sender, a, Punishment.Type.TEMPIPBAN, silent);
            case "unban" -> unban(sender, a);
            case "unbanip" -> unbanIp(sender, a);
            case "unmute" -> unmute(sender, a);
            case "history" -> history(sender, a);
            default -> {
                return false;
            }
        }
        return true;
    }

    private static boolean isTemp(Punishment.Type t) {
        return t == Punishment.Type.TEMPBAN || t == Punishment.Type.TEMPMUTE || t == Punishment.Type.TEMPIPBAN;
    }

    private String staffName(CommandSender s) {
        return s instanceof Player p ? p.getName() : "Console";
    }

    private UUID staffUuid(CommandSender s) {
        return s instanceof Player p ? p.getUniqueId() : null;
    }

    private void punish(CommandSender sender, List<String> a, Punishment.Type type, boolean silent) {
        boolean temp = isTemp(type);
        if (a.size() < (temp ? 2 : 1)) {
            msg.send(sender, "punishments.usage." + type.key());
            return;
        }
        String target = a.get(0);
        long expires = -1;
        int reasonStart = 1;
        if (temp) {
            long d = Fmt.parseDuration(a.get(1));
            if (d <= 0) {
                msg.send(sender, "general.invalid-duration", "input", a.get(1));
                return;
            }
            expires = System.currentTimeMillis() + d;
            reasonStart = 2;
        }
        String reason = reasonStart < a.size() ? String.join(" ", a.subList(reasonStart, a.size()))
                : plugin.getConfig().getString("punishments.default-reason", "No reason specified");
        if (reason.length() > 500) reason = reason.substring(0, 500);
        final long exp = expires;
        final String why = reason;

        if (type == Punishment.Type.KICK) {
            Player t = Bukkit.getPlayerExact(target);
            if (t == null) {
                msg.send(sender, "general.player-not-online", "player", target);
                return;
            }
        }

        // IP ban by raw address
        if (type.isIpBan() && isIp(target)) {
            plugin.db().async(c -> manager.insert(c, type, null, null, target, why, staffName(sender), staffUuid(sender), exp),
                    p -> applied(sender, p, silent), err -> msg.send(sender, "general.database-error"));
            return;
        }

        plugin.players().resolve(target, rec -> {
            if (rec == null) {
                msg.send(sender, "general.player-never-joined", "player", target);
                return;
            }
            Player online = Bukkit.getPlayer(rec.uuid());
            if (online != null && sender instanceof Player && online.hasPermission("sheeputil.punish.exempt")) {
                msg.send(sender, "punishments.exempt", "player", rec.name());
                return;
            }
            String ip = rec.ip();
            if (online != null) {
                InetSocketAddress addr = online.getAddress();
                if (addr != null && addr.getAddress() != null) ip = addr.getAddress().getHostAddress();
            }
            if (type.isIpBan() && ip == null) {
                msg.send(sender, "punishments.no-ip", "player", rec.name());
                return;
            }
            final String finalIp = ip;
            plugin.db().async(c -> manager.insert(c, type, rec.uuid(), rec.name(), finalIp, why, staffName(sender),
                    staffUuid(sender), exp), p -> applied(sender, p, silent), err -> msg.send(sender, "general.database-error"));
        });
    }

    /** Runs on the main thread after the punishment was saved. */
    private void applied(CommandSender sender, Punishment p, boolean silent) {
        Player online = p.uuid() == null ? null : Bukkit.getPlayer(UUID.fromString(p.uuid()));
        switch (p.type()) {
            case BAN, TEMPBAN, KICK -> {
                if (online != null) online.kick(manager.screen(p));
            }
            case IPBAN, TEMPIPBAN -> {
                Component screen = manager.screen(p);
                for (Player pl : new ArrayList<>(Bukkit.getOnlinePlayers())) {
                    InetSocketAddress addr = pl.getAddress();
                    if (addr != null && addr.getAddress() != null && addr.getAddress().getHostAddress().equals(p.ip())) {
                        pl.kick(screen);
                    }
                }
            }
            case MUTE, TEMPMUTE -> {
                if (online != null) {
                    PlayerData pd = plugin.players().get(online.getUniqueId());
                    if (pd != null) pd.mute = p;
                    msg.send(online, "punishments." + p.type().key() + ".notify", p.placeholders());
                }
            }
            case WARN -> {
                if (online != null) msg.send(online, "punishments.warn.notify", p.placeholders());
            }
        }
        announce("punishments." + p.type().key() + ".broadcast", silent, p.placeholders());
        if (!(sender instanceof Player sp && sp.hasPermission("sheeputil.punish.notify"))) {
            msg.send(sender, "punishments.done", p.placeholders());
        }
    }

    private void announce(String path, boolean silent, Object... kv) {
        String raw = msg.raw(path);
        if (raw.isEmpty()) return;
        boolean everyone = !silent && plugin.getConfig().getBoolean("punishments.broadcast", true);
        Component c = Msg.parse(raw, kv);
        if (silent) c = msg.get("punishments.silent-prefix").append(c);
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (everyone || p.hasPermission("sheeputil.punish.notify")) p.sendMessage(c);
        }
        Bukkit.getConsoleSender().sendMessage(c);
    }

    private static boolean isIp(String s) {
        return IPV4.matcher(s).matches() || (s.contains(":") && s.matches("[0-9a-fA-F:]+"));
    }

    private void unban(CommandSender sender, List<String> a) {
        if (a.isEmpty()) {
            msg.send(sender, "punishments.usage.unban");
            return;
        }
        withRecord(sender, a.get(0), rec -> plugin.db().async(
                c -> manager.remove(c, rec.uuid(), null, staffName(sender), Punishment.Type.BAN, Punishment.Type.TEMPBAN),
                count -> {
                    if (count > 0) announce("punishments.unban.broadcast", false, "player", rec.name(), "staff", staffName(sender));
                    else msg.send(sender, "punishments.not-banned", "player", rec.name());
                }));
    }

    private void unbanIp(CommandSender sender, List<String> a) {
        if (a.isEmpty()) {
            msg.send(sender, "punishments.usage.unbanip");
            return;
        }
        String target = a.get(0);
        Consumer<String> doUnban = ip -> plugin.db().async(
                c -> manager.remove(c, null, ip, staffName(sender), Punishment.Type.IPBAN, Punishment.Type.TEMPIPBAN),
                count -> {
                    if (count > 0) announce("punishments.unbanip.broadcast", false, "player", target, "staff", staffName(sender));
                    else msg.send(sender, "punishments.not-banned", "player", target);
                });
        if (isIp(target)) {
            doUnban.accept(target);
            return;
        }
        withRecord(sender, target, rec -> {
            if (rec.ip() == null) msg.send(sender, "punishments.no-ip", "player", rec.name());
            else doUnban.accept(rec.ip());
        });
    }

    private void unmute(CommandSender sender, List<String> a) {
        if (a.isEmpty()) {
            msg.send(sender, "punishments.usage.unmute");
            return;
        }
        withRecord(sender, a.get(0), rec -> plugin.db().async(
                c -> manager.remove(c, rec.uuid(), null, staffName(sender), Punishment.Type.MUTE, Punishment.Type.TEMPMUTE),
                count -> {
                    Player online = Bukkit.getPlayer(rec.uuid());
                    if (online != null) {
                        PlayerData pd = plugin.players().get(online.getUniqueId());
                        if (pd != null) pd.mute = null;
                    }
                    if (count > 0) {
                        if (online != null) msg.send(online, "punishments.unmute.notify", "staff", staffName(sender));
                        announce("punishments.unmute.broadcast", false, "player", rec.name(), "staff", staffName(sender));
                    } else {
                        msg.send(sender, "punishments.not-muted", "player", rec.name());
                    }
                }));
    }

    private void history(CommandSender sender, List<String> a) {
        if (a.isEmpty()) {
            msg.send(sender, "punishments.usage.history");
            return;
        }
        withRecord(sender, a.get(0), rec -> plugin.db().async(c -> manager.history(c, rec.uuid(), rec.ip(), 15), list -> {
            msg.send(sender, "punishments.history.header", "player", rec.name(), "count", list.size());
            if (list.isEmpty()) {
                msg.send(sender, "punishments.history.empty");
                return;
            }
            for (Punishment p : list) {
                boolean active = p.active() && !p.expired();
                msg.send(sender, active ? "punishments.history.entry-active" : "punishments.history.entry-inactive",
                        p.placeholders());
            }
        }));
    }

    private void withRecord(CommandSender sender, String name, Consumer<OfflineRecord> then) {
        plugin.players().resolve(name, rec -> {
            if (rec == null) msg.send(sender, "general.player-never-joined", "player", name);
            else then.accept(rec);
        });
    }

    @Override
    public List<String> onTabComplete(@NotNull CommandSender sender, @NotNull Command cmd, @NotNull String label, String @NotNull [] args) {
        String name = cmd.getName().toLowerCase(Locale.ROOT);
        if (args.length == 1) return filter(plugin.onlineNames(), args[0]);
        if (args.length == 2 && (name.startsWith("temp"))) return filter(List.of("30m", "1h", "12h", "1d", "3d", "7d", "30d"), args[1]);
        return List.of();
    }

    static List<String> filter(List<String> options, String input) {
        String in = input.toLowerCase(Locale.ROOT);
        List<String> out = new ArrayList<>();
        for (String o : options) if (o.toLowerCase(Locale.ROOT).startsWith(in)) out.add(o);
        return out;
    }
}
