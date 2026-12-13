package com.sheeputil.papi;

import com.sheeputil.SheepUtil;
import com.sheeputil.data.PlayerData;
import com.sheeputil.events.EventManager;
import com.sheeputil.util.Fmt;
import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.bukkit.OfflinePlayer;
import org.jetbrains.annotations.NotNull;

/**
 * %sheeputil_session%, %sheeputil_session_seconds%, %sheeputil_playtime%, %sheeputil_balance%,
 * %sheeputil_balance_raw%, %sheeputil_vanished%, %sheeputil_event_name%, %sheeputil_event_score%,
 * %sheeputil_event_rank%, %sheeputil_event_time_left%, %sheeputil_nickname% (with &amp; colour codes),
 * %sheeputil_nickname_plain%, %sheeputil_pvp%, %sheeputil_keepinv%
 */
public class SheepExpansion extends PlaceholderExpansion {

    private final SheepUtil plugin;

    public SheepExpansion(SheepUtil plugin) {
        this.plugin = plugin;
    }

    @Override
    public @NotNull String getIdentifier() {
        return "sheeputil";
    }

    @Override
    public @NotNull String getAuthor() {
        return "SheepUtil";
    }

    @Override
    @SuppressWarnings("deprecation")
    public @NotNull String getVersion() {
        return plugin.getDescription().getVersion();
    }

    @Override
    public boolean persist() {
        return true;
    }

    @Override
    public String onRequest(OfflinePlayer player, @NotNull String params) {
        if (player == null) return "";
        PlayerData pd = plugin.players().get(player.getUniqueId());
        EventManager.ActiveEvent ev = plugin.events().active();
        return switch (params.toLowerCase()) {
            case "session" -> Fmt.time(pd == null ? 0 : pd.session());
            case "session_seconds" -> String.valueOf(pd == null ? 0 : pd.session() / 1000);
            case "playtime" -> Fmt.time(pd == null ? 0 : pd.playtime());
            case "playtime_hours" -> String.valueOf(pd == null ? 0 : pd.playtime() / 3_600_000L);
            case "balance" -> Fmt.money(pd == null ? 0 : pd.balance);
            case "balance_raw" -> String.valueOf(pd == null ? 0 : pd.balance);
            case "vanished" -> String.valueOf(player.getPlayer() != null && plugin.vanish().isVanished(player.getPlayer()));
            case "online" -> String.valueOf(plugin.vanish().visibleCount());
            case "event_name" -> ev == null ? "" : ev.name;
            case "event_score" -> ev == null ? "0" : String.valueOf(ev.score(player.getUniqueId()));
            case "event_rank" -> {
                int r = ev == null ? 0 : ev.rank(player.getUniqueId());
                yield r <= 0 ? "-" : String.valueOf(r);
            }
            case "event_time_left" -> ev == null ? "" : Fmt.clock(ev.end - System.currentTimeMillis());
            case "nickname" -> player.getPlayer() == null ? String.valueOf(player.getName()) : plugin.nicks().legacy(player.getPlayer());
            case "nickname_plain" -> player.getPlayer() == null ? String.valueOf(player.getName()) : plugin.nicks().plain(player.getPlayer());
            case "pvp" -> pd == null ? "" : (pd.pvp ? "on" : "off");
            case "keepinv" -> pd == null ? "" : (pd.keepInventory ? "on" : "off");
            default -> null;
        };
    }
}
