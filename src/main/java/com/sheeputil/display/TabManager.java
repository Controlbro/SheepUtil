package com.sheeputil.display;

import com.sheeputil.SheepUtil;
import com.sheeputil.util.Msg;
import com.sheeputil.util.Placeholders;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;

/** Tab list header / footer and optional name format. */
public class TabManager implements Listener {

    private final SheepUtil plugin;
    private boolean formatWasEnabled;

    public TabManager(SheepUtil plugin) {
        this.plugin = plugin;
    }

    public void tick() {
        FileConfiguration cfg = plugin.getConfig();
        if (!cfg.getBoolean("tab.enabled", true)) return;
        String header = String.join("<newline>", cfg.getStringList("tab.header"));
        String footer = String.join("<newline>", cfg.getStringList("tab.footer"));
        boolean format = cfg.getBoolean("tab.player-name-format.enabled", false);
        String nameFormat = cfg.getString("tab.player-name-format.format", "{player}");
        for (Player p : Bukkit.getOnlinePlayers()) update(p, header, footer, format, nameFormat);
        if (!format && formatWasEnabled) {
            // back to plain names (or nicknames)
            for (Player p : Bukkit.getOnlinePlayers()) plugin.nicks().apply(p);
        } else if (!format) {
            // keep LuckPerms prefixes up to date (e.g. after someone buys a rank)
            for (Player p : Bukkit.getOnlinePlayers()) plugin.nicks().applyTabName(p);
        }
        formatWasEnabled = format;
    }

    private void update(Player p, String header, String footer, boolean format, String nameFormat) {
        Component h = header.isEmpty() ? Component.empty() : Msg.parse(Placeholders.apply(p, header));
        Component f = footer.isEmpty() ? Component.empty() : Msg.parse(Placeholders.apply(p, footer));
        p.sendPlayerListHeaderAndFooter(h, f);
        if (format) p.playerListName(Msg.parse(Placeholders.apply(p, nameFormat)));
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        plugin.later(5, () -> {
            if (!e.getPlayer().isOnline()) return;
            FileConfiguration cfg = plugin.getConfig();
            if (!cfg.getBoolean("tab.enabled", true)) return;
            update(e.getPlayer(), String.join("<newline>", cfg.getStringList("tab.header")),
                    String.join("<newline>", cfg.getStringList("tab.footer")),
                    cfg.getBoolean("tab.player-name-format.enabled", false),
                    cfg.getString("tab.player-name-format.format", "{player}"));
        });
    }
}
