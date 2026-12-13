package com.sheeputil.teleport;

import com.sheeputil.SheepUtil;
import org.bukkit.Location;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.player.PlayerTeleportEvent.TeleportCause;
import org.jetbrains.annotations.NotNull;

import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * /back: remembers where a player was before any teleport (/home, /tpa, /warp, /spawn, /rtp, /tp from other plugins,
 * ...) or where they died. Using /back again goes back to where you used it.
 */
public class BackManager implements Listener, CommandExecutor {

    /** Ender pearls, portals, beds etc. are normal movement, not "teleports" for /back. */
    private static final Set<TeleportCause> TRACKED = EnumSet.of(TeleportCause.PLUGIN, TeleportCause.COMMAND);

    private final SheepUtil plugin;
    private final Map<UUID, Location> last = new ConcurrentHashMap<>();
    private final Map<UUID, Boolean> lastWasDeath = new ConcurrentHashMap<>();

    public BackManager(SheepUtil plugin) {
        this.plugin = plugin;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent e) {
        if (!TRACKED.contains(e.getCause())) return;
        Location from = e.getFrom();
        if (from.getWorld() == null) return;
        // tiny "teleports" (e.g. plugins nudging a player) don't count
        if (e.getTo().getWorld() == from.getWorld() && e.getTo().distanceSquared(from) < 4) return;
        remember(e.getPlayer(), from, false);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onDeath(PlayerDeathEvent e) {
        if (!plugin.getConfig().getBoolean("back.on-death", true)) return;
        Player p = e.getEntity();
        if (!p.hasPermission("sheeputil.back.death")) return;
        remember(p, p.getLocation(), true);
    }

    private void remember(Player p, Location loc, boolean death) {
        last.put(p.getUniqueId(), loc.clone());
        lastWasDeath.put(p.getUniqueId(), death);
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender, @NotNull Command cmd, @NotNull String label, String @NotNull [] args) {
        if (!(sender instanceof Player p)) {
            plugin.msg().send(sender, "general.players-only");
            return true;
        }
        Location to = last.get(p.getUniqueId());
        if (to == null || !to.isWorldLoaded()) {
            plugin.msg().send(p, "back.none");
            return true;
        }
        boolean death = lastWasDeath.getOrDefault(p.getUniqueId(), false);
        plugin.teleports().teleport(p, to.clone(), () -> plugin.msg().send(p, death ? "back.death" : "back.teleported"));
        return true;
    }
}
