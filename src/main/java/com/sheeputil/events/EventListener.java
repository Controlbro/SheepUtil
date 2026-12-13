package com.sheeputil.events;

import com.sheeputil.SheepUtil;
import org.bukkit.block.Block;
import org.bukkit.entity.Animals;
import org.bukkit.entity.Enemy;
import org.bukkit.entity.Item;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.player.PlayerFishEvent;

import java.util.Set;

public class EventListener implements Listener {

    private final EventManager events;

    public EventListener(SheepUtil plugin) {
        this.events = plugin.events();
    }

    private static long key(Block b) {
        long pos = ((long) b.getX() & 0x7FFFFFFL) | (((long) b.getZ() & 0x7FFFFFFL) << 27) | ((long) b.getY() << 54);
        return pos * 31L + b.getWorld().getUID().hashCode();
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent e) {
        if (events.trackPlaced()) events.markPlaced(key(e.getBlockPlaced()));
        if (events.matches(EventManager.Type.PLACE, e.getBlockPlaced().getType().name())) {
            events.addScore(e.getPlayer(), 1);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) {
        if (!events.isRunning(EventManager.Type.MINE)) return;
        if (events.consumePlaced(key(e.getBlock()))) return;
        if (events.matches(EventManager.Type.MINE, e.getBlock().getType().name())) {
            events.addScore(e.getPlayer(), 1);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onDeath(EntityDeathEvent e) {
        LivingEntity dead = e.getEntity();
        Player killer = dead.getKiller();
        if (killer == null) return;
        if (dead instanceof Player) {
            if (events.isRunning(EventManager.Type.PLAYERKILL) && !dead.equals(killer)) events.addScore(killer, 1);
            return;
        }
        if (!events.isRunning(EventManager.Type.KILL)) return;
        Set<String> targets = events.targets();
        boolean match = targets.isEmpty()
                || targets.contains(dead.getType().name())
                || (targets.contains("ANIMALS") && dead instanceof Animals)
                || (targets.contains("MONSTERS") && dead instanceof Enemy);
        if (match) events.addScore(killer, 1);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onFish(PlayerFishEvent e) {
        if (e.getState() != PlayerFishEvent.State.CAUGHT_FISH || !(e.getCaught() instanceof Item item)) return;
        if (events.matches(EventManager.Type.FISH, item.getItemStack().getType().name())) {
            events.addScore(e.getPlayer(), 1);
        }
    }
}
