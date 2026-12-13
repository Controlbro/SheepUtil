package com.sheeputil.nick;

import com.sheeputil.SheepUtil;
import com.sheeputil.data.PlayerData;
import com.sheeputil.util.Cmds;
import com.sheeputil.util.Msg;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.jetbrains.annotations.NotNull;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * Nicknames: /nick, /resetnick, /realname.
 * Players can use &amp;0-&amp;f colours, &amp;l &amp;m &amp;n &amp;o &amp;r formats and &amp;#RRGGBB (or &lt;#RRGGBB&gt;) hex
 * colours. &amp;k (obfuscated) is never allowed. The nickname is shown in chat and in the tab list.
 */
public class NickManager implements CommandExecutor, TabCompleter, Listener {

    /** Result of reading what a player typed. */
    public record Parsed(String stored, String mini, String plain, Component component, String error, Object[] errorArgs) {
        public boolean ok() {
            return error == null;
        }
    }

    private static final MiniMessage MM = MiniMessage.miniMessage();
    private static final Pattern HEX_TAG = Pattern.compile("(?i)<#([0-9a-f]{6})>");
    private static final Pattern MAGIC = Pattern.compile("(?i)&k");
    private static final String COLOURS = "0123456789abcdef";
    private static final String[] COLOUR_TAGS = {"black", "dark_blue", "dark_green", "dark_aqua", "dark_red",
            "dark_purple", "gold", "gray", "dark_gray", "blue", "green", "aqua", "red", "light_purple", "yellow", "white"};
    private static final LegacyComponentSerializer LEGACY_AMP = LegacyComponentSerializer.builder()
            .character('&').hexColors().build();

    private final SheepUtil plugin;
    /** Parsed nick per stored text, so the tab list doesn't re-parse every tick. */
    private final Map<String, Parsed> cache = new ConcurrentHashMap<>();

    public NickManager(SheepUtil plugin) {
        this.plugin = plugin;
    }

    public void clearCache() {
        cache.clear();
    }

    // ------------------------------------------------------------------ parsing

    /** Reads a nickname typed by a player. Never lets players use MiniMessage tags or &amp;k. */
    public Parsed parse(String input) {
        return parse(plugin.getConfig(), input);
    }

    public static Parsed parse(FileConfiguration cfg, String input) {
        boolean colours = cfg.getBoolean("nick.allow-colors", true);
        boolean formats = cfg.getBoolean("nick.allow-formats", true);
        boolean hex = cfg.getBoolean("nick.allow-hex", true);
        int min = Math.max(1, cfg.getInt("nick.min-length", 3));
        int max = Math.max(min, Math.min(32, cfg.getInt("nick.max-length", 16)));
        Pattern allowed;
        try {
            allowed = Pattern.compile(cfg.getString("nick.allowed-characters", "[A-Za-z0-9_]+"));
        } catch (Exception e) {
            allowed = Pattern.compile("[A-Za-z0-9_]+");
        }

        String s = input.trim().replace('§', '&');
        s = HEX_TAG.matcher(s).replaceAll("&#$1");
        if (MAGIC.matcher(s).find()) return error("nick.no-magic");
        if (s.length() > 256) return error("nick.too-long", "min", min, "max", max);

        StringBuilder mini = new StringBuilder();
        StringBuilder plain = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '&' && i + 1 < s.length()) {
                char next = Character.toLowerCase(s.charAt(i + 1));
                if (next == '#' && i + 7 < s.length() && s.substring(i + 2, i + 8).matches("[0-9a-fA-F]{6}")) {
                    if (!hex) return error("nick.hex-not-allowed");
                    mini.append("<reset><#").append(s, i + 2, i + 8).append('>');
                    i += 7;
                    continue;
                }
                int colour = COLOURS.indexOf(next);
                if (colour >= 0) {
                    if (!colours) return error("nick.colors-not-allowed");
                    mini.append("<reset><").append(COLOUR_TAGS[colour]).append('>');
                    i++;
                    continue;
                }
                String format = switch (next) {
                    case 'l' -> "<bold>";
                    case 'm' -> "<strikethrough>";
                    case 'n' -> "<underlined>";
                    case 'o' -> "<italic>";
                    case 'r' -> "<reset>";
                    default -> null;
                };
                if (format != null) {
                    if (!formats && next != 'r') return error("nick.formats-not-allowed");
                    mini.append(format);
                    i++;
                    continue;
                }
            }
            plain.append(c);
            mini.append(MM.escapeTags(String.valueOf(c)));
        }

        String p = plain.toString();
        if (p.length() < min || p.length() > max) return error("nick.too-long", "min", min, "max", max);
        if (!allowed.matcher(p).matches()) return error("nick.invalid-chars");

        String prefix = cfg.getString("nick.prefix", "");
        String full = (prefix == null ? "" : Msg.legacyToMini(prefix)) + mini;
        Component component;
        try {
            component = MM.deserialize(full);
        } catch (Exception e) {
            return error("nick.invalid-chars");
        }
        return new Parsed(s, full, p, component, null, null);
    }

    private static Parsed error(String path, Object... args) {
        return new Parsed(null, null, null, null, path, args);
    }

    /** Parsed version of a stored nickname (null if it's no longer valid, e.g. after a config change). */
    private Parsed stored(String nick) {
        if (nick == null) return null;
        Parsed p = cache.computeIfAbsent(nick, this::parse);
        return p.ok() ? p : null;
    }

    // ------------------------------------------------------------------ display

    private Parsed current(Player p) {
        PlayerData pd = plugin.players().get(p);
        return pd == null ? null : stored(pd.nick);
    }

    /** The nickname as a component, or null if the player has none. */
    public Component nickComponent(Player p) {
        Parsed parsed = current(p);
        return parsed == null ? null : parsed.component();
    }

    /** Nickname (or real name) as safe MiniMessage text - used for {nickname} in the tab list / scoreboard. */
    public String mini(Player p) {
        Parsed parsed = current(p);
        return parsed == null ? Msg.escape(p.getName()) : parsed.mini();
    }

    /** Nickname (or real name) without colours. */
    public String plain(Player p) {
        Parsed parsed = current(p);
        return parsed == null ? p.getName() : parsed.plain();
    }

    /** Nickname with &amp; colour codes (&amp;#RRGGBB for hex), for other plugins via PlaceholderAPI. */
    public String legacy(Player p) {
        Parsed parsed = current(p);
        return parsed == null ? p.getName() : LEGACY_AMP.serialize(parsed.component());
    }

    /** Shows the player's nickname in chat (display name) and the tab list. */
    public void apply(Player p) {
        Component name = nickComponent(p);
        p.displayName(name);
        applyTabName(p);
    }

    /**
     * Tab list name when tab.player-name-format is off: LuckPerms prefix + nickname + suffix (tab.show-prefix),
     * or just the nickname. Only sends an update when the name actually changed.
     */
    public void applyTabName(Player p) {
        FileConfiguration cfg = plugin.getConfig();
        if (cfg.getBoolean("tab.player-name-format.enabled", false)) return; // TabManager uses the custom format
        Component listName = nickComponent(p);
        if (cfg.getBoolean("tab.show-prefix", true)) {
            String prefix = plugin.luckPerms().prefix(p);
            String suffix = plugin.luckPerms().suffix(p);
            if (!prefix.isEmpty() || !suffix.isEmpty()) {
                // the name sits inside the prefix's colour, like LuckPerms' "&6[Donator] &e" convention
                listName = Msg.parse(Msg.legacyToMini(prefix) + mini(p) + Msg.legacyToMini(suffix));
            }
        }
        Component current = p.playerListName();
        if (listName == null) {
            if (!current.equals(Component.text(p.getName()))) p.playerListName(null);
        } else if (!listName.equals(current)) {
            p.playerListName(listName);
        }
    }

    @EventHandler(priority = EventPriority.LOW)
    public void onJoin(PlayerJoinEvent e) {
        apply(e.getPlayer());
    }

    // ------------------------------------------------------------------ changing nicknames

    /**
     * Sets (or with null removes) the nickname of an online player after checking that nobody else uses that name.
     * done gets true if it worked.
     */
    public void setNick(CommandSender by, Player target, String input, Consumer<Boolean> done) {
        PlayerData pd = plugin.players().get(target);
        if (pd == null) {
            plugin.msg().send(by, "general.still-loading");
            done.accept(false);
            return;
        }
        if (input == null) {
            pd.nick = null;
            plugin.players().saveSettings(pd, null);
            apply(target);
            done.accept(true);
            return;
        }
        Parsed parsed = parse(input);
        if (!parsed.ok()) {
            plugin.msg().send(by, parsed.error(), parsed.errorArgs());
            done.accept(false);
            return;
        }
        if (!plugin.getConfig().getBoolean("nick.unique", true)) {
            finishSet(pd, target, parsed, done);
            return;
        }
        UUID uuid = target.getUniqueId();
        String plainName = parsed.plain();
        plugin.db().async(c -> {
            try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM " + plugin.db().t("players")
                    + " WHERE LOWER(name)=LOWER(?) AND uuid<>? LIMIT 1")) {
                ps.setString(1, plainName);
                ps.setString(2, uuid.toString());
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) return true;
                }
            }
            try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM " + plugin.db().t("player_settings")
                    + " WHERE LOWER(nick_plain)=LOWER(?) AND uuid<>? LIMIT 1")) {
                ps.setString(1, plainName);
                ps.setString(2, uuid.toString());
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next();
                }
            }
        }, taken -> {
            if (taken) {
                plugin.msg().send(by, "nick.taken");
                done.accept(false);
            } else if (!target.isOnline()) {
                done.accept(false);
            } else {
                finishSet(pd, target, parsed, done);
            }
        }, err -> {
            plugin.msg().send(by, "general.database-error");
            done.accept(false);
        });
    }

    private void finishSet(PlayerData pd, Player target, Parsed parsed, Consumer<Boolean> done) {
        pd.nick = parsed.stored();
        cache.put(parsed.stored(), parsed);
        plugin.players().saveSettings(pd, parsed.plain());
        apply(target);
        done.accept(true);
    }

    /** Sends a message where {nick} is replaced with a coloured nickname. */
    public void sendWithNick(CommandSender to, String path, Component nick, Object... kv) {
        String raw = plugin.msg().raw(path);
        if (raw.isEmpty()) return;
        Component msg = Msg.parse(raw, kv);
        if (nick != null) msg = msg.replaceText(b -> b.matchLiteral("{nick}").replacement(nick));
        to.sendMessage(msg);
    }

    /** /nick for the player themselves (also used by /settings). */
    public void setOwn(Player p, String input) {
        if (input == null || input.equalsIgnoreCase("off") || input.equalsIgnoreCase("reset")) {
            resetOwn(p);
            return;
        }
        setNick(p, p, input, ok -> {
            if (ok) sendWithNick(p, "nick.set", nickComponent(p));
        });
    }

    public void resetOwn(Player p) {
        PlayerData pd = plugin.players().get(p);
        if (pd != null && pd.nick == null) {
            plugin.msg().send(p, "nick.no-nick");
            return;
        }
        setNick(p, p, null, ok -> {
            if (ok) plugin.msg().send(p, "nick.reset");
        });
    }

    // ------------------------------------------------------------------ commands

    @Override
    public boolean onCommand(@NotNull CommandSender sender, @NotNull Command cmd, @NotNull String label, String @NotNull [] args) {
        switch (cmd.getName().toLowerCase(Locale.ROOT)) {
            case "nick" -> nickCommand(sender, args);
            case "resetnick" -> resetCommand(sender, args);
            case "realname" -> realnameCommand(sender, args);
            default -> {
            }
        }
        return true;
    }

    private boolean canEditOthers(CommandSender sender) {
        return sender.hasPermission("sheeputil.nick.others");
    }

    private void nickCommand(CommandSender sender, String[] args) {
        if (args.length == 1 && sender instanceof Player p) {
            setOwn(p, args[0]);
            return;
        }
        if (args.length == 2 && canEditOthers(sender)) {
            Player target = Bukkit.getPlayerExact(args[0]);
            if (target == null) {
                plugin.msg().send(sender, "general.player-not-online", "player", args[0]);
                return;
            }
            if (args[1].equalsIgnoreCase("off") || args[1].equalsIgnoreCase("reset")) {
                resetOther(sender, args[0]);
                return;
            }
            setNick(sender, target, args[1], ok -> {
                if (!ok) return;
                sendWithNick(sender, "nick.set-other", nickComponent(target), "player", target.getName());
                if (target != sender) sendWithNick(target, "nick.changed-by-staff", nickComponent(target));
            });
            return;
        }
        if (!(sender instanceof Player) && args.length < 2) {
            plugin.msg().send(sender, "general.players-only");
            return;
        }
        plugin.msg().send(sender, canEditOthers(sender) ? "nick.usage-others" : "nick.usage");
    }

    private void resetCommand(CommandSender sender, String[] args) {
        if (args.length == 0) {
            if (sender instanceof Player p) resetOwn(p);
            else plugin.msg().send(sender, "nick.usage-reset");
            return;
        }
        if (sender instanceof Player p && args[0].equalsIgnoreCase(p.getName())) {
            resetOwn(p);
            return;
        }
        if (!canEditOthers(sender)) {
            plugin.msg().send(sender, "general.no-permission");
            return;
        }
        resetOther(sender, args[0]);
    }

    /** Removes the nickname of any player, online or offline. */
    private void resetOther(CommandSender sender, String name) {
        Player online = Bukkit.getPlayerExact(name);
        if (online != null) {
            PlayerData pd = plugin.players().get(online);
            if (pd != null && pd.nick == null) {
                plugin.msg().send(sender, "nick.no-nick-other", "player", online.getName());
                return;
            }
            setNick(sender, online, null, ok -> {
                if (!ok) return;
                plugin.msg().send(sender, "nick.reset-other", "player", online.getName());
                if (online != sender) plugin.msg().send(online, "nick.reset-by-staff");
            });
            return;
        }
        plugin.players().resolve(name, record -> {
            if (record == null) {
                plugin.msg().send(sender, "general.player-never-joined", "player", name);
                return;
            }
            plugin.db().async(c -> plugin.players().clearNick(c, record.uuid()), changed -> {
                if (changed > 0) plugin.msg().send(sender, "nick.reset-other", "player", record.name());
                else plugin.msg().send(sender, "nick.no-nick-other", "player", record.name());
            }, err -> plugin.msg().send(sender, "general.database-error"));
        });
    }

    private void realnameCommand(CommandSender sender, String[] args) {
        if (args.length != 1) {
            plugin.msg().send(sender, "nick.usage-realname");
            return;
        }
        String query = args[0].replaceAll("(?i)[&§](#[0-9a-f]{6}|[0-9a-fk-or])", "");
        String like = "%" + query.toLowerCase(Locale.ROOT).replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
        plugin.db().async(c -> {
            List<String[]> rows = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement("SELECT p.name, s.nick, p.uuid FROM " + plugin.db().t("player_settings")
                    + " s JOIN " + plugin.db().t("players") + " p ON p.uuid = s.uuid WHERE s.nick IS NOT NULL"
                    + " AND LOWER(s.nick_plain) LIKE ? ESCAPE '!' ORDER BY p.last_join DESC LIMIT 10")) {
                ps.setString(1, like);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) rows.add(new String[]{rs.getString(1), rs.getString(2), rs.getString(3)});
                }
            }
            return rows;
        }, rows -> {
            if (rows.isEmpty()) {
                plugin.msg().send(sender, "nick.realname-none", "nick", query);
                return;
            }
            plugin.msg().send(sender, "nick.realname-header", "nick", query);
            for (String[] row : rows) {
                Parsed parsed = stored(row[1]);
                boolean online = Bukkit.getPlayer(UUID.fromString(row[2])) != null;
                sendWithNick(sender, online ? "nick.realname-entry-online" : "nick.realname-entry",
                        parsed == null ? Component.text(row[1]) : parsed.component(), "player", row[0]);
            }
        }, err -> plugin.msg().send(sender, "general.database-error"));
    }

    @Override
    public List<String> onTabComplete(@NotNull CommandSender sender, @NotNull Command cmd, @NotNull String label, String @NotNull [] args) {
        String name = cmd.getName().toLowerCase(Locale.ROOT);
        if (args.length == 1) {
            List<String> options = new ArrayList<>();
            switch (name) {
                case "nick" -> {
                    options.add("off");
                    if (canEditOthers(sender)) options.addAll(plugin.onlineNames());
                }
                case "resetnick" -> {
                    if (canEditOthers(sender)) options.addAll(plugin.onlineNames());
                }
                case "realname" -> {
                    for (Player p : Bukkit.getOnlinePlayers()) {
                        if (nickComponent(p) != null && (plugin.vanish() == null || !plugin.vanish().isVanished(p))) {
                            options.add(plain(p));
                        }
                    }
                }
                default -> {
                }
            }
            return Cmds.filter(options, args[0]);
        }
        if (args.length == 2 && name.equals("nick") && canEditOthers(sender)) return Cmds.filter(List.of("off"), args[1]);
        return List.of();
    }
}
