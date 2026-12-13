package com.sheeputil.punish;

import com.sheeputil.SheepUtil;
import com.sheeputil.data.PlayerData;
import io.papermc.paper.event.player.AsyncChatEvent;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;

import java.sql.SQLException;
import java.util.Locale;
import java.util.logging.Level;

public class PunishListener implements Listener {

    private final SheepUtil plugin;

    public PunishListener(SheepUtil plugin) {
        this.plugin = plugin;
    }

    @EventHandler(priority = EventPriority.LOW)
    public void onPreLogin(AsyncPlayerPreLoginEvent e) {
        if (e.getLoginResult() != AsyncPlayerPreLoginEvent.Result.ALLOWED) return;
        try {
            Punishment ban = plugin.punishments().findActiveBan(e.getUniqueId(), e.getAddress().getHostAddress());
            if (ban != null) {
                e.disallow(AsyncPlayerPreLoginEvent.Result.KICK_BANNED, plugin.punishments().screen(ban));
            }
        } catch (SQLException ex) {
            plugin.getLogger().log(Level.SEVERE, "Ban check failed for " + e.getName(), ex);
            if (plugin.getConfig().getBoolean("database.deny-login-on-error", true)) {
                e.disallow(AsyncPlayerPreLoginEvent.Result.KICK_OTHER, plugin.msg().get("general.database-login-error"));
            }
        }
    }

    private Punishment activeMute(Player p) {
        PlayerData pd = plugin.players().get(p.getUniqueId());
        if (pd == null || pd.mute == null) return null;
        if (pd.mute.expired()) {
            pd.mute = null;
            return null;
        }
        return pd.mute;
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onChat(AsyncChatEvent e) {
        Punishment mute = activeMute(e.getPlayer());
        if (mute == null) return;
        e.setCancelled(true);
        plugin.msg().send(e.getPlayer(), "punishments." + mute.type().key() + ".chat", mute.placeholders());
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onCommand(PlayerCommandPreprocessEvent e) {
        Punishment mute = activeMute(e.getPlayer());
        if (mute == null) return;
        String root = e.getMessage().substring(1).split(" ")[0].toLowerCase(Locale.ROOT);
        int colon = root.indexOf(':');
        if (colon >= 0) root = root.substring(colon + 1);
        for (String blocked : plugin.getConfig().getStringList("punishments.muted-blocked-commands")) {
            if (blocked.equalsIgnoreCase(root)) {
                e.setCancelled(true);
                plugin.msg().send(e.getPlayer(), "punishments." + mute.type().key() + ".chat", mute.placeholders());
                return;
            }
        }
    }
}
