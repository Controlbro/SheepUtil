package com.sheeputil.util;

import com.sheeputil.SheepUtil;
import com.sheeputil.data.PlayerData;
import com.sheeputil.events.EventManager;
import com.sheeputil.papi.PapiHook;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

/** Built-in {placeholders} used by the scoreboard, tab list and announcements. */
public final class Placeholders {

    private Placeholders() {
    }

    public static String apply(Player p, String text) {
        SheepUtil plugin = SheepUtil.get();
        if (text.indexOf('{') >= 0) {
            text = Msg.format(text);
            PlayerData pd = plugin.players().get(p.getUniqueId());
            text = rep(text, "{player}", p.getName());
            // already safe MiniMessage (built by NickManager from &-codes only)
            if (text.contains("{nickname}")) text = text.replace("{nickname}", plugin.nicks().mini(p));
            // LuckPerms prefix / suffix (written by staff, so colour codes in them are kept)
            if (text.contains("{lp_prefix}")) text = text.replace("{lp_prefix}", Msg.legacyToMini(plugin.luckPerms().prefix(p)));
            if (text.contains("{lp_suffix}")) text = text.replace("{lp_suffix}", Msg.legacyToMini(plugin.luckPerms().suffix(p)));
            if (text.contains("{lp_group}")) text = text.replace("{lp_group}", Msg.escape(plugin.luckPerms().group(p)));
            text = rep(text, "{pvp}", plugin.pvp().pvp(p) ? "On" : "Off");
            text = rep(text, "{keepinv}", plugin.pvp().keepInventory(p) ? "On" : "Off");
            text = rep(text, "{online}", String.valueOf(plugin.vanish().visibleCount()));
            text = rep(text, "{max_players}", String.valueOf(Bukkit.getMaxPlayers()));
            text = rep(text, "{session}", Fmt.time(pd == null ? 0 : pd.session()));
            text = rep(text, "{playtime}", Fmt.time(pd == null ? 0 : pd.playtime()));
            text = rep(text, "{balance}", Fmt.money(pd == null ? 0 : pd.balance));
            text = rep(text, "{ping}", String.valueOf(p.getPing()));
            text = rep(text, "{world}", p.getWorld().getName());
            text = rep(text, "{tps}", String.format("%.1f", Math.min(20.0, Bukkit.getTPS()[0])));
            if (text.contains("{event_")) {
                EventManager ev = plugin.events();
                EventManager.ActiveEvent active = ev.active();
                text = rep(text, "{event_name}", active == null ? "None" : active.name);
                text = rep(text, "{event_time_left}", active == null ? "-" : Fmt.clock(active.end - System.currentTimeMillis()));
                text = rep(text, "{event_score}", active == null ? "0" : Fmt.number(active.score(p.getUniqueId())));
                int rank = active == null ? 0 : active.rank(p.getUniqueId());
                text = rep(text, "{event_rank}", rank <= 0 ? "-" : String.valueOf(rank));
            }
        }
        if (plugin.hasPlaceholderApi() && text.indexOf('%') >= 0) {
            text = Msg.legacyToMini(PapiHook.apply(p, text));
        }
        return text;
    }

    private static String rep(String text, String key, String value) {
        if (!text.contains(key)) return text;
        return text.replace(key, Msg.escape(value));
    }
}
