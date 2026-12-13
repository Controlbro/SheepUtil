package com.sheeputil.util;

import com.sheeputil.SheepUtil;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Loads messages.yml and turns MiniMessage / legacy text into components. */
public class Msg {

    private static final MiniMessage MM = MiniMessage.miniMessage();
    /** &amp;#RRGGBB (but not &amp;&amp;#RRGGBB, which shows the code as text). */
    private static final Pattern HEX = Pattern.compile("(?<!&)[&§]#([0-9a-fA-F]{6})");
    private static final Map<Character, String> LEGACY = new HashMap<>();
    private static Msg instance;

    static {
        String codes = "0123456789abcdefklmnor";
        String[] tags = {"black", "dark_blue", "dark_green", "dark_aqua", "dark_red", "dark_purple", "gold", "gray",
                "dark_gray", "blue", "green", "aqua", "red", "light_purple", "yellow", "white", "obfuscated", "bold",
                "strikethrough", "underlined", "italic", "reset"};
        for (int i = 0; i < codes.length(); i++) LEGACY.put(codes.charAt(i), "<" + tags[i] + ">");
    }

    private final SheepUtil plugin;
    private YamlConfiguration cfg = new YamlConfiguration();

    public Msg(SheepUtil plugin) {
        this.plugin = plugin;
        instance = this;
        reload();
    }

    public static Msg get() {
        return instance;
    }

    public void reload() {
        cfg = YamlConfiguration.loadConfiguration(new File(plugin.getDataFolder(), "messages.yml"));
        try (InputStream in = plugin.getResource("messages.yml")) {
            if (in != null) {
                cfg.setDefaults(YamlConfiguration.loadConfiguration(new InputStreamReader(in, StandardCharsets.UTF_8)));
            }
        } catch (IOException ignored) {
        }
    }

    public String prefix() {
        return cfg.getString("prefix", "");
    }

    /** Raw string for a path. Lists are joined with newlines. */
    public String raw(String path) {
        if (cfg.isList(path)) return String.join("<newline>", cfg.getStringList(path));
        String s = cfg.getString(path);
        return s == null ? "<red>Missing message: " + path : s;
    }

    public String rawOr(String path, String def) {
        String s = cfg.getString(path);
        return s == null ? def : s;
    }

    public List<String> rawList(String path) {
        if (cfg.isList(path)) return cfg.getStringList(path);
        String s = cfg.getString(path);
        return s == null ? List.of() : List.of(s);
    }

    public Component get(String path, Object... kv) {
        return parse(raw(path), kv);
    }

    public List<Component> list(String path, Object... kv) {
        List<Component> out = new ArrayList<>();
        for (String line : rawList(path)) out.add(parse(line, kv));
        return out;
    }

    public void send(CommandSender to, String path, Object... kv) {
        String r = raw(path);
        if (r.isEmpty()) return;
        to.sendMessage(parse(r, kv));
    }

    public void broadcast(String path, Object... kv) {
        String r = raw(path);
        if (r.isEmpty()) return;
        Component c = parse(r, kv);
        Bukkit.getOnlinePlayers().forEach(p -> p.sendMessage(c));
        Bukkit.getConsoleSender().sendMessage(c);
    }

    public void broadcastPerm(String permission, String path, Object... kv) {
        String r = raw(path);
        if (r.isEmpty()) return;
        Component c = parse(r, kv);
        for (Player p : Bukkit.getOnlinePlayers()) if (p.hasPermission(permission)) p.sendMessage(c);
        Bukkit.getConsoleSender().sendMessage(c);
    }

    /**
     * Parses MiniMessage (and legacy &amp; codes). Placeholders are given as key/value pairs and written as {key}
     * in the text. Values are escaped so players can't inject formatting.
     */
    public static Component parse(String text, Object... kv) {
        return MM.deserialize(format(text, kv));
    }

    /** Applies prefix, legacy conversion and placeholders but doesn't parse yet. */
    public static String format(String text, Object... kv) {
        if (text == null) return "";
        if (instance != null && text.contains("{prefix}")) text = text.replace("{prefix}", instance.prefix());
        text = legacyToMini(text);
        for (int i = 0; i + 1 < kv.length; i += 2) {
            String value = String.valueOf(kv[i + 1]);
            text = text.replace("{" + kv[i] + "}", MM.escapeTags(value));
        }
        return text;
    }

    public static String legacyToMini(String s) {
        if (s.indexOf('&') < 0 && s.indexOf('§') < 0) return s;
        Matcher m = HEX.matcher(s);
        s = m.replaceAll("<#$1>");
        StringBuilder out = new StringBuilder(s.length() + 16);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '&' && i + 1 < s.length() && s.charAt(i + 1) == '&') {
                out.append('&'); // "&&a" shows "&a" as text
                i++;
                continue;
            }
            if ((c == '&' || c == '§') && i + 1 < s.length()) {
                String tag = LEGACY.get(Character.toLowerCase(s.charAt(i + 1)));
                if (tag != null) {
                    out.append(tag);
                    i++;
                    continue;
                }
            }
            out.append(c);
        }
        return out.toString();
    }

    public static String plain(Component c) {
        return PlainTextComponentSerializer.plainText().serialize(c);
    }

    public static String escape(String s) {
        return MM.escapeTags(s);
    }
}
