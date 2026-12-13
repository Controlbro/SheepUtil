package com.sheeputil.chat;

import com.sheeputil.SheepUtil;
import com.sheeputil.util.Msg;
import com.sheeputil.util.Placeholders;
import io.papermc.paper.chat.ChatRenderer;
import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;

import java.util.List;
import java.util.regex.Pattern;

/**
 * Chat format from config.yml -> chat. Supports {prefix} {suffix} {group} (LuckPerms), {nickname} {player}
 * {message}, all scoreboard placeholders, PlaceholderAPI %placeholders%, &amp; colour codes, &amp;#RRGGBB and
 * MiniMessage tags. Players can colour their own messages with the sheeputil.chat.* permissions.
 */
public class ChatFormatter implements Listener {

    private static final MiniMessage MM = MiniMessage.miniMessage();
    private static final Pattern HEX_TAG = Pattern.compile("(?i)<#([0-9a-f]{6})>");
    private static final String COLOURS = "0123456789abcdef";
    private static final String[] COLOUR_TAGS = {"black", "dark_blue", "dark_green", "dark_aqua", "dark_red",
            "dark_purple", "gold", "gray", "dark_gray", "blue", "green", "aqua", "red", "light_purple", "yellow", "white"};

    private final SheepUtil plugin;
    private final LuckPermsHook luckPerms;

    public ChatFormatter(SheepUtil plugin) {
        this.plugin = plugin;
        this.luckPerms = plugin.luckPerms();
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onChat(AsyncChatEvent e) {
        FileConfiguration cfg = plugin.getConfig();
        if (!cfg.getBoolean("chat.enabled", true)) return;
        Player p = e.getPlayer();

        // Colour codes the player typed (only with permission)
        boolean colours = p.hasPermission("sheeputil.chat.color");
        boolean formats = p.hasPermission("sheeputil.chat.format");
        boolean hex = p.hasPermission("sheeputil.chat.hex");
        boolean magic = p.hasPermission("sheeputil.chat.magic");
        if (colours || formats || hex || magic) {
            String typed = PlainTextComponentSerializer.plainText().serialize(e.message());
            if (typed.indexOf('&') >= 0 || typed.contains("<#")) {
                e.message(MM.deserialize(colourise(typed, colours, formats, hex, magic)));
            }
        }

        String format = formatFor(p, cfg);
        Component name = nameComponent(p, cfg);
        e.renderer(ChatRenderer.viewerUnaware((source, displayName, message) -> {
            try {
                return MM.deserialize(format, TagResolver.resolver(
                        Placeholder.component("sheep_name", name),
                        Placeholder.component("sheep_message", message)));
            } catch (Exception ex) {
                return Component.text().append(name).append(Component.text(": ")).append(message).build();
            }
        }));
    }

    /** The chat format with everything except the name and the message filled in (MiniMessage text). */
    private String formatFor(Player p, FileConfiguration cfg) {
        String format = cfg.getString("chat.format", "{prefix}{nickname}{suffix}<dark_gray> » <white>{message}");
        ConfigurationSection groups = cfg.getConfigurationSection("chat.group-formats");
        if (groups != null) {
            String primary = luckPerms.group(p);
            if (!primary.isEmpty() && groups.isString(primary)) {
                format = groups.getString(primary);
            } else {
                // first group in the list the player is in (LuckPerms gives members "group.<name>")
                for (String group : groups.getKeys(false)) {
                    if (p.isPermissionSet("group." + group) && p.hasPermission("group." + group)) {
                        format = groups.getString(group, format);
                        break;
                    }
                }
            }
        }
        // LuckPerms values are written by staff: & codes and MiniMessage are allowed in them
        format = format.replace("{prefix}", Msg.legacyToMini(luckPerms.prefix(p)))
                .replace("{suffix}", Msg.legacyToMini(luckPerms.suffix(p)))
                .replace("{group}", Msg.escape(luckPerms.group(p)))
                .replace("{nickname}", "<sheep_name>")
                .replace("{displayname}", "<sheep_name>")
                .replace("{name}", "<sheep_name>")
                .replace("{message}", "<sheep_message>");
        return Placeholders.apply(p, format);
    }

    /** The player's nickname (or name) with the hover text and click action from the config. */
    private Component nameComponent(Player p, FileConfiguration cfg) {
        Component nick = plugin.nicks().nickComponent(p);
        Component name = nick != null ? nick : Component.text(p.getName());
        List<String> hover = cfg.getStringList("chat.name-hover");
        if (!hover.isEmpty()) {
            Component text = Component.empty();
            for (int i = 0; i < hover.size(); i++) {
                if (i > 0) text = text.append(Component.newline());
                text = text.append(Msg.parse(Placeholders.apply(p, hover.get(i))));
            }
            name = name.hoverEvent(HoverEvent.showText(text));
        }
        String click = cfg.getString("chat.name-click", "");
        if (click != null && !click.isBlank()) {
            String command = click.replace("{player}", p.getName());
            name = name.clickEvent(ClickEvent.suggestCommand(command));
        }
        return name;
    }

    /** Turns &amp;-codes typed by a player into safe MiniMessage (everything else stays plain text). */
    public static String colourise(String input, boolean colours, boolean formats, boolean hex, boolean magic) {
        String s = HEX_TAG.matcher(input).replaceAll("&#$1");
        StringBuilder out = new StringBuilder();
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            String tag = null;
            int skip = 0;
            if (c == '&' && i + 1 < s.length()) {
                char next = Character.toLowerCase(s.charAt(i + 1));
                if (next == '#' && i + 7 < s.length() && s.substring(i + 2, i + 8).matches("[0-9a-fA-F]{6}")) {
                    if (hex) {
                        tag = "<reset><#" + s.substring(i + 2, i + 8) + ">";
                        skip = 7;
                    }
                } else if (COLOURS.indexOf(next) >= 0) {
                    if (colours) {
                        tag = "<reset><" + COLOUR_TAGS[COLOURS.indexOf(next)] + ">";
                        skip = 1;
                    }
                } else {
                    String f = switch (next) {
                        case 'l' -> formats ? "<bold>" : null;
                        case 'm' -> formats ? "<strikethrough>" : null;
                        case 'n' -> formats ? "<underlined>" : null;
                        case 'o' -> formats ? "<italic>" : null;
                        case 'k' -> magic ? "<obfuscated>" : null;
                        case 'r' -> (colours || formats) ? "<reset>" : null;
                        default -> null;
                    };
                    if (f != null) {
                        tag = f;
                        skip = 1;
                    }
                }
            }
            if (tag != null) {
                out.append(MM.escapeTags(text.toString()));
                text.setLength(0);
                out.append(tag);
                i += skip;
            } else {
                text.append(c);
            }
        }
        out.append(MM.escapeTags(text.toString()));
        return out.toString();
    }
}
