package com.sheeputil.pvp;

import com.sheeputil.SheepUtil;
import com.sheeputil.data.PlayerData;
import com.sheeputil.util.Cmds;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.AreaEffectCloud;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.TNTPrimed;
import org.bukkit.entity.Tameable;
import org.bukkit.entity.ThrownPotion;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.AreaEffectCloudApplyEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.entity.PotionSplashEvent;
import org.bukkit.event.player.PlayerFishEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectTypeCategory;
import org.bukkit.potion.PotionType;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Personal PvP and keep-inventory switches.
 * PvP: off by default. A player can only hurt another player if BOTH have PvP on.
 * Keep inventory: on by default. Players who turn it off drop their items when they die.
 */
public class PvpManager implements CommandExecutor, TabCompleter, Listener {

    private final SheepUtil plugin;
    private final Map<UUID, Long> lastNotice = new ConcurrentHashMap<>();

    public PvpManager(SheepUtil plugin) {
        this.plugin = plugin;
    }

    // ------------------------------------------------------------------ state

    public boolean pvp(Player p) {
        PlayerData pd = plugin.players().get(p);
        return pd == null ? plugin.getConfig().getBoolean("pvp.default", false) : pd.pvp;
    }

    public boolean keepInventory(Player p) {
        PlayerData pd = plugin.players().get(p);
        return pd == null ? plugin.getConfig().getBoolean("keep-inventory.default", true) : pd.keepInventory;
    }

    /** Seconds left before this player may switch PvP off (or keep-inventory on) after a fight. 0 = free. */
    public long combatSecondsLeft(Player p) {
        PlayerData pd = plugin.players().get(p);
        if (pd == null || pd.lastCombat == 0) return 0;
        long lock = plugin.getConfig().getLong("pvp.combat-lock-seconds", 15) * 1000L;
        long left = pd.lastCombat + lock - System.currentTimeMillis();
        return left <= 0 ? 0 : (left + 999) / 1000;
    }

    /** Turns PvP on/off and tells the player. Returns false if it couldn't be changed. */
    public boolean setPvp(Player p, boolean on) {
        PlayerData pd = plugin.players().get(p);
        if (pd == null) {
            plugin.msg().send(p, "general.still-loading");
            return false;
        }
        if (!on && pd.pvp) {
            long left = combatSecondsLeft(p);
            if (left > 0) {
                plugin.msg().send(p, "pvp.in-combat", "seconds", left);
                return false;
            }
        }
        pd.pvp = on;
        plugin.players().saveSettings(pd, plugin.nicks().plain(p));
        plugin.msg().send(p, on ? "pvp.enabled" : "pvp.disabled");
        return true;
    }

    public boolean setKeepInventory(Player p, boolean on) {
        PlayerData pd = plugin.players().get(p);
        if (pd == null) {
            plugin.msg().send(p, "general.still-loading");
            return false;
        }
        if (on && !pd.keepInventory) {
            long left = combatSecondsLeft(p);
            if (left > 0) {
                plugin.msg().send(p, "keepinv.in-combat", "seconds", left);
                return false;
            }
        }
        pd.keepInventory = on;
        plugin.players().saveSettings(pd, plugin.nicks().plain(p));
        plugin.msg().send(p, on ? "keepinv.enabled" : "keepinv.disabled");
        return true;
    }

    // ------------------------------------------------------------------ commands: /pvp [on|off]  /keepinv [on|off]

    @Override
    public boolean onCommand(@NotNull CommandSender sender, @NotNull Command cmd, @NotNull String label, String @NotNull [] args) {
        if (!(sender instanceof Player p)) {
            plugin.msg().send(sender, "general.players-only");
            return true;
        }
        boolean isPvp = cmd.getName().equalsIgnoreCase("pvp");
        boolean current = isPvp ? pvp(p) : keepInventory(p);
        Boolean wanted = args.length == 0 ? Boolean.valueOf(!current) : switch (args[0].toLowerCase(Locale.ROOT)) {
            case "on", "enable", "true", "yes" -> Boolean.TRUE;
            case "off", "disable", "false", "no" -> Boolean.FALSE;
            case "status", "info" -> null;
            default -> null;
        };
        if (wanted == null) {
            plugin.msg().send(p, isPvp ? (current ? "pvp.status-on" : "pvp.status-off")
                    : (current ? "keepinv.status-on" : "keepinv.status-off"));
            return true;
        }
        if (wanted == current) {
            plugin.msg().send(p, isPvp ? (current ? "pvp.already-on" : "pvp.already-off")
                    : (current ? "keepinv.already-on" : "keepinv.already-off"));
            return true;
        }
        if (isPvp) setPvp(p, wanted);
        else setKeepInventory(p, wanted);
        return true;
    }

    @Override
    public List<String> onTabComplete(@NotNull CommandSender sender, @NotNull Command cmd, @NotNull String label, String @NotNull [] args) {
        return args.length == 1 ? Cmds.filter(List.of("on", "off", "status"), args[0]) : List.of();
    }

    // ------------------------------------------------------------------ PvP protection

    /** The player responsible for damage done by an entity (arrows, tridents, TNT, pets, ...), or null. */
    private static Player responsible(Entity damager) {
        if (damager instanceof Player p) return p;
        if (damager instanceof Projectile proj && proj.getShooter() instanceof Player p) return p;
        if (damager instanceof TNTPrimed tnt && tnt.getSource() instanceof Player p) return p;
        if (damager instanceof AreaEffectCloud cloud && cloud.getSource() instanceof Player p) return p;
        if (damager instanceof Tameable pet && pet.isTamed() && pet.getOwner() instanceof Player p) return p;
        return null;
    }

    /** True if attacker may hurt victim. Optionally tells the attacker why not. */
    private boolean allowed(Player attacker, Player victim, boolean tell) {
        if (attacker.equals(victim)) return true;
        if (!pvp(attacker)) {
            if (tell) notice(attacker, "pvp.blocked-self", "player", victim.getName());
            return false;
        }
        if (!pvp(victim)) {
            if (tell) notice(attacker, "pvp.blocked-target", "player", victim.getName());
            return false;
        }
        return true;
    }

    private void notice(Player p, String path, Object... kv) {
        long now = System.currentTimeMillis();
        Long last = lastNotice.get(p.getUniqueId());
        if (last != null && now - last < 2000) return;
        lastNotice.put(p.getUniqueId(), now);
        p.sendActionBar(plugin.msg().get(path, kv));
    }

    private void markCombat(Player a, Player b) {
        long now = System.currentTimeMillis();
        PlayerData pa = plugin.players().get(a);
        PlayerData pb = plugin.players().get(b);
        if (pa != null) pa.lastCombat = now;
        if (pb != null) pb.lastCombat = now;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDamage(EntityDamageByEntityEvent e) {
        if (!(e.getEntity() instanceof Player victim)) return;
        Player attacker = responsible(e.getDamager());
        if (attacker == null || attacker.equals(victim)) return;
        if (allowed(attacker, victim, true)) {
            markCombat(attacker, victim);
        } else {
            e.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onSplash(PotionSplashEvent e) {
        ThrownPotion potion = e.getPotion();
        if (!(potion.getShooter() instanceof Player thrower) || !harmful(potion.getEffects())) return;
        for (LivingEntity target : e.getAffectedEntities()) {
            if (target instanceof Player victim && !allowed(thrower, victim, true)) e.setIntensity(target, 0);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onCloud(AreaEffectCloudApplyEvent e) {
        AreaEffectCloud cloud = e.getEntity();
        if (!(cloud.getSource() instanceof Player thrower)) return;
        List<PotionEffect> effects = new ArrayList<>(cloud.getCustomEffects());
        PotionType base = cloud.getBasePotionType();
        if (base != null) effects.addAll(base.getPotionEffects());
        if (!harmful(effects)) return;
        e.getAffectedEntities().removeIf(t -> t instanceof Player victim && !allowed(thrower, victim, false));
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onFish(PlayerFishEvent e) {
        if (e.getState() == PlayerFishEvent.State.CAUGHT_ENTITY && e.getCaught() instanceof Player victim
                && !allowed(e.getPlayer(), victim, true)) {
            e.setCancelled(true);
            e.getHook().remove();
        }
    }

    private static boolean harmful(Collection<PotionEffect> effects) {
        for (PotionEffect effect : effects) {
            if (effect.getType().getCategory() == PotionEffectTypeCategory.HARMFUL) return true;
        }
        return false;
    }

    // ------------------------------------------------------------------ keep inventory

    @EventHandler(priority = EventPriority.HIGH)
    public void onDeath(PlayerDeathEvent e) {
        Player p = e.getEntity();
        if (!keepInventory(p)) return;
        e.setKeepInventory(true);
        e.getDrops().clear();
        if (plugin.getConfig().getBoolean("keep-inventory.keep-xp", true)) {
            e.setKeepLevel(true);
            e.setDroppedExp(0);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        lastNotice.remove(e.getPlayer().getUniqueId());
    }
}
