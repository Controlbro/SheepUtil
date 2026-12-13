package com.sheeputil.vanish;

import com.sheeputil.SheepUtil;
import com.sheeputil.util.Cmds;
import com.sheeputil.util.Msg;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.EntityTargetLivingEntityEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.persistence.PersistentDataType;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** /vanish - hides staff from players without sheeputil.vanish.see. Persists across relogs. */
public class VanishManager implements Listener, CommandExecutor, TabCompleter {

    private static final String SEE = "sheeputil.vanish.see";

    private final SheepUtil plugin;
    private final Msg msg;
    private final NamespacedKey key;
    private final Set<UUID> vanished = ConcurrentHashMap.newKeySet();

    public VanishManager(SheepUtil plugin) {
        this.plugin = plugin;
        this.msg = plugin.msg();
        this.key = new NamespacedKey(plugin, "vanished");
    }

    public boolean isVanished(Player p) {
        return vanished.contains(p.getUniqueId());
    }

    public int visibleCount() {
        int n = 0;
        for (Player p : Bukkit.getOnlinePlayers()) if (!vanished.contains(p.getUniqueId())) n++;
        return n;
    }

    public void setVanished(Player p, boolean vanish) {
        boolean fake = plugin.getConfig().getBoolean("vanish.fake-messages", true);
        if (vanish) {
            vanished.add(p.getUniqueId());
            p.getPersistentDataContainer().set(key, PersistentDataType.BYTE, (byte) 1);
        } else {
            vanished.remove(p.getUniqueId());
            p.getPersistentDataContainer().remove(key);
        }
        for (Player other : Bukkit.getOnlinePlayers()) {
            if (other.equals(p)) continue;
            if (vanish && !other.hasPermission(SEE)) {
                other.hidePlayer(plugin, p);
                if (fake) other.sendMessage(Component.translatable("multiplayer.player.left", NamedTextColor.YELLOW, p.displayName()));
            } else if (!vanish) {
                boolean wasHidden = !other.canSee(p);
                other.showPlayer(plugin, p);
                if (fake && wasHidden) other.sendMessage(Component.translatable("multiplayer.player.joined", NamedTextColor.YELLOW, p.displayName()));
            }
        }
        if (vanish) {
            p.setSleepingIgnored(true);
            msg.send(p, "vanish.enabled");
            msg.broadcastPerm(SEE, "vanish.staff-enabled", "player", p.getName());
        } else {
            p.setSleepingIgnored(false);
            msg.send(p, "vanish.disabled");
            msg.broadcastPerm(SEE, "vanish.staff-disabled", "player", p.getName());
        }
    }

    /** After a reload, re-apply vanish for online players. */
    public void restoreOnlinePlayers() {
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (p.getPersistentDataContainer().has(key, PersistentDataType.BYTE)) {
                vanished.add(p.getUniqueId());
                for (Player other : Bukkit.getOnlinePlayers()) {
                    if (!other.equals(p) && !other.hasPermission(SEE)) other.hidePlayer(plugin, p);
                }
            }
        }
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender, @NotNull Command cmd, @NotNull String label, String @NotNull [] args) {
        Player target;
        if (args.length > 0) {
            if (!sender.hasPermission("sheeputil.vanish.others")) {
                msg.send(sender, "general.no-permission");
                return true;
            }
            target = Bukkit.getPlayerExact(args[0]);
            if (target == null) {
                msg.send(sender, "general.player-not-online", "player", args[0]);
                return true;
            }
        } else if (sender instanceof Player p) {
            target = p;
        } else {
            msg.send(sender, "general.players-only");
            return true;
        }
        setVanished(target, !isVanished(target));
        if (target != sender) {
            msg.send(sender, isVanished(target) ? "vanish.other-enabled" : "vanish.other-disabled", "player", target.getName());
        }
        return true;
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        // hide already-vanished staff from the joining player
        if (!p.hasPermission(SEE)) {
            for (UUID id : vanished) {
                Player v = Bukkit.getPlayer(id);
                if (v != null) p.hidePlayer(plugin, v);
            }
        }
        if (p.getPersistentDataContainer().has(key, PersistentDataType.BYTE)) {
            if (!p.hasPermission("sheeputil.vanish")) {
                p.getPersistentDataContainer().remove(key);
                return;
            }
            vanished.add(p.getUniqueId());
            p.setSleepingIgnored(true);
            for (Player other : Bukkit.getOnlinePlayers()) {
                if (!other.equals(p) && !other.hasPermission(SEE)) other.hidePlayer(plugin, p);
            }
            if (plugin.getConfig().getBoolean("vanish.hide-join-quit-messages", true)) e.joinMessage(null);
            msg.send(p, "vanish.still-vanished");
            msg.broadcastPerm(SEE, "vanish.silent-join", "player", p.getName());
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onQuit(PlayerQuitEvent e) {
        if (vanished.remove(e.getPlayer().getUniqueId())
                && plugin.getConfig().getBoolean("vanish.hide-join-quit-messages", true)) {
            e.quitMessage(null);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onTarget(EntityTargetLivingEntityEvent e) {
        if (e.getTarget() instanceof Player p && isVanished(p)
                && plugin.getConfig().getBoolean("vanish.prevent-mob-targeting", true)) {
            e.setCancelled(true);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onPickup(EntityPickupItemEvent e) {
        if (e.getEntity() instanceof Player p && isVanished(p)
                && plugin.getConfig().getBoolean("vanish.prevent-item-pickup", true)) {
            e.setCancelled(true);
        }
    }

    public void tick() {
        if (!plugin.getConfig().getBoolean("vanish.action-bar-reminder", true)) return;
        Component bar = msg.get("vanish.action-bar");
        for (UUID id : vanished) {
            Player p = Bukkit.getPlayer(id);
            if (p != null) p.sendActionBar(bar);
        }
    }

    @Override
    public List<String> onTabComplete(@NotNull CommandSender sender, @NotNull Command cmd, @NotNull String label, String @NotNull [] args) {
        if (args.length == 1 && sender.hasPermission("sheeputil.vanish.others")) {
            return Cmds.filter(Bukkit.getOnlinePlayers().stream().map(Player::getName).toList(), args[0]);
        }
        return List.of();
    }
}
