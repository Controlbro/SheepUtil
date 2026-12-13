package com.sheeputil.teleport;

import com.sheeputil.SheepUtil;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.scheduler.BukkitTask;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

/** Teleports with a configurable "don't move" warmup. */
public class Teleports implements Listener {

    private final SheepUtil plugin;
    private final Map<UUID, BukkitTask> pending = new HashMap<>();
    private final Map<UUID, Long> skipWarmup = new HashMap<>();

    public Teleports(SheepUtil plugin) {
        this.plugin = plugin;
    }

    public void teleport(Player p, Location to, Runnable onArrive) {
        teleport(p, () -> to, onArrive);
    }

    /** The player's next teleport (within 15 seconds) has no warmup - used by command portals, e.g. for /rtp. */
    public void skipNextWarmup(Player p) {
        skipWarmup.put(p.getUniqueId(), System.currentTimeMillis() + 15_000L);
    }

    /** Destination is evaluated when the warmup finishes (so /tpa goes to where the target is now). */
    public void teleport(Player p, Supplier<Location> to, Runnable onArrive) {
        cancel(p.getUniqueId());
        int warmup = plugin.getConfig().getInt("teleport.warmup-seconds", 3);
        Long skipUntil = skipWarmup.remove(p.getUniqueId());
        boolean skip = skipUntil != null && skipUntil > System.currentTimeMillis();
        if (warmup <= 0 || skip || p.hasPermission("sheeputil.teleport.bypass")) {
            go(p, to.get(), onArrive);
            return;
        }
        boolean cancelOnMove = plugin.getConfig().getBoolean("teleport.cancel-on-move", true);
        plugin.msg().send(p, "teleport.warmup", "seconds", warmup);
        Location start = p.getLocation().clone();
        BukkitTask task = new BukkitRunnable() {
            int ticks = 0;

            @Override
            public void run() {
                if (!p.isOnline()) {
                    finish();
                    return;
                }
                Location now = p.getLocation();
                if (cancelOnMove && (now.getWorld() != start.getWorld() || now.distanceSquared(start) > 0.36)) {
                    finish();
                    plugin.msg().send(p, "teleport.cancelled");
                    return;
                }
                ticks += 5;
                if (ticks >= warmup * 20) {
                    finish();
                    Location dest = to.get();
                    if (dest == null) {
                        plugin.msg().send(p, "teleport.failed");
                        return;
                    }
                    go(p, dest, onArrive);
                }
            }

            private void finish() {
                cancel();
                pending.remove(p.getUniqueId());
            }
        }.runTaskTimer(plugin, 5L, 5L);
        pending.put(p.getUniqueId(), task);
    }

    private void go(Player p, Location dest, Runnable onArrive) {
        if (dest == null || dest.getWorld() == null) {
            plugin.msg().send(p, "teleport.failed");
            return;
        }
        p.teleportAsync(dest, PlayerTeleportEvent.TeleportCause.PLUGIN).thenAccept(ok -> plugin.sync(() -> {
            if (!ok) plugin.msg().send(p, "teleport.failed");
            else if (onArrive != null) onArrive.run();
        }));
    }

    public void cancel(UUID uuid) {
        BukkitTask t = pending.remove(uuid);
        if (t != null) t.cancel();
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        cancel(e.getPlayer().getUniqueId());
        skipWarmup.remove(e.getPlayer().getUniqueId());
    }
}
