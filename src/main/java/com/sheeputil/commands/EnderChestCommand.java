package com.sheeputil.commands;

import com.sheeputil.SheepUtil;
import com.sheeputil.util.Cmds;
import org.bukkit.Bukkit;
import org.bukkit.Sound;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * /ec opens your own ender chest (sheeputil.enderchest).
 * /ec <player> opens someone else's (sheeputil.enderchest.others); taking or adding items needs
 * sheeputil.enderchest.others.edit, otherwise it is view-only.
 */
public class EnderChestCommand implements CommandExecutor, TabCompleter, Listener {

    private final SheepUtil plugin;
    /** Players looking at someone else's ender chest without permission to change it. */
    private final Set<UUID> viewOnly = ConcurrentHashMap.newKeySet();

    public EnderChestCommand(SheepUtil plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender, @NotNull Command cmd, @NotNull String label, String @NotNull [] args) {
        if (!(sender instanceof Player p)) {
            plugin.msg().send(sender, "general.players-only");
            return true;
        }
        if (args.length == 0 || args[0].equalsIgnoreCase(p.getName())) {
            p.openInventory(p.getEnderChest());
            p.playSound(p.getLocation(), Sound.BLOCK_ENDER_CHEST_OPEN, 0.6f, 1f);
            return true;
        }
        if (!p.hasPermission("sheeputil.enderchest.others")) {
            plugin.msg().send(p, "enderchest.no-permission-others");
            return true;
        }
        Player target = Bukkit.getPlayerExact(args[0]);
        if (target == null) {
            plugin.msg().send(p, "enderchest.offline", "player", args[0]);
            return true;
        }
        boolean edit = p.hasPermission("sheeputil.enderchest.others.edit");
        p.openInventory(target.getEnderChest());
        // after openInventory: opening closes the old window, which would clear the flag again
        if (edit) viewOnly.remove(p.getUniqueId());
        else viewOnly.add(p.getUniqueId());
        plugin.msg().send(p, edit ? "enderchest.opened-other" : "enderchest.opened-other-view", "player", target.getName());
        return true;
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onClick(InventoryClickEvent e) {
        if (viewOnly.contains(e.getWhoClicked().getUniqueId())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onDrag(InventoryDragEvent e) {
        if (viewOnly.contains(e.getWhoClicked().getUniqueId())) e.setCancelled(true);
    }

    @EventHandler
    public void onClose(InventoryCloseEvent e) {
        viewOnly.remove(e.getPlayer().getUniqueId());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        viewOnly.remove(e.getPlayer().getUniqueId());
    }

    @Override
    public List<String> onTabComplete(@NotNull CommandSender sender, @NotNull Command cmd, @NotNull String label, String @NotNull [] args) {
        if (args.length != 1 || !sender.hasPermission("sheeputil.enderchest.others")) return List.of();
        List<String> names = new ArrayList<>();
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (!(sender instanceof Player s) || s.canSee(p)) names.add(p.getName());
        }
        return Cmds.filter(names, args[0]);
    }
}
