package com.sheeputil.portals;

import com.sheeputil.SheepUtil;
import com.sheeputil.util.Cmds;
import com.sheeputil.util.Items;
import com.sheeputil.util.Msg;
import io.papermc.paper.event.entity.EntityInsideBlockEvent;
import org.bukkit.Axis;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Orientable;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPhysicsEvent;
import org.bukkit.event.entity.EntityPortalEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerPortalEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.jetbrains.annotations.NotNull;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Command portals. /portalwand gives a wand: left-click a block = corner 1, right-click = corner 2.
 * /portalwand set &lt;nether|end&gt; &lt;command&gt; fills the empty blocks between the corners with portal blocks;
 * walking into them runs the command (as the player, or as the console with a "console:" prefix).
 * Stored in plugins/SheepUtil/portals.yml.
 */
public class PortalManager implements Listener, CommandExecutor, TabCompleter {

    public enum Type { NETHER, END }

    public record Portal(String name, String world, int x1, int y1, int z1, int x2, int y2, int z2, Type type, String command) {
        boolean contains(Block b) {
            return b.getWorld().getName().equals(world)
                    && b.getX() >= x1 && b.getX() <= x2 && b.getY() >= y1 && b.getY() <= y2 && b.getZ() >= z1 && b.getZ() <= z2;
        }

        Material material() {
            return type == Type.NETHER ? Material.NETHER_PORTAL : Material.END_PORTAL;
        }
    }

    private record Selection(String world, int[] pos1, int[] pos2) {}

    private final SheepUtil plugin;
    private final Msg msg;
    private final NamespacedKey wandKey;
    private final File file;
    private final Map<String, Portal> portals = new LinkedHashMap<>();
    private final Map<UUID, Selection> selections = new ConcurrentHashMap<>();
    /** Portal a player is standing in, so the command runs once per entry. */
    private final Map<UUID, String> inside = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastUse = new ConcurrentHashMap<>();

    public PortalManager(SheepUtil plugin) {
        this.plugin = plugin;
        this.msg = plugin.msg();
        this.wandKey = new NamespacedKey(plugin, "portal_wand");
        this.file = new File(plugin.getDataFolder(), "portals.yml");
    }

    // ------------------------------------------------------------------ storage

    public void load() {
        portals.clear();
        if (!file.exists()) return;
        YamlConfiguration y = YamlConfiguration.loadConfiguration(file);
        ConfigurationSection s = y.getConfigurationSection("portals");
        if (s == null) return;
        for (String name : s.getKeys(false)) {
            ConfigurationSection p = s.getConfigurationSection(name);
            if (p == null) continue;
            try {
                Type type = Type.valueOf(p.getString("type", "NETHER").toUpperCase(Locale.ROOT));
                portals.put(name.toLowerCase(Locale.ROOT), new Portal(name, p.getString("world"),
                        p.getInt("x1"), p.getInt("y1"), p.getInt("z1"), p.getInt("x2"), p.getInt("y2"), p.getInt("z2"),
                        type, p.getString("command", "")));
            } catch (IllegalArgumentException e) {
                plugin.getLogger().warning("portals.yml: portal " + name + " has an unknown type (use nether or end).");
            }
        }
    }

    private void save() {
        YamlConfiguration y = new YamlConfiguration();
        y.options().setHeader(List.of("Portals made with /portalwand. You can edit 'command' here, then /sheeputil reload.",
                "command runs as the player; start it with console: to run it from the console ({player} = their name)."));
        for (Portal p : portals.values()) {
            String base = "portals." + p.name() + ".";
            y.set(base + "type", p.type().name().toLowerCase(Locale.ROOT));
            y.set(base + "command", p.command());
            y.set(base + "world", p.world());
            y.set(base + "x1", p.x1());
            y.set(base + "y1", p.y1());
            y.set(base + "z1", p.z1());
            y.set(base + "x2", p.x2());
            y.set(base + "y2", p.y2());
            y.set(base + "z2", p.z2());
        }
        try {
            y.save(file);
        } catch (IOException e) {
            plugin.getLogger().warning("Could not save portals.yml: " + e.getMessage());
        }
    }

    private Portal portalAt(Block b) {
        for (Portal p : portals.values()) if (p.contains(b)) return p;
        return null;
    }

    // ------------------------------------------------------------------ wand

    private ItemStack wand() {
        ItemStack item = Items.button("portals.wand", Material.BLAZE_ROD);
        item.editMeta(m -> {
            m.getPersistentDataContainer().set(wandKey, PersistentDataType.BYTE, (byte) 1);
            m.setEnchantmentGlintOverride(true);
        });
        return item;
    }

    private boolean isWand(ItemStack item) {
        return item != null && item.hasItemMeta()
                && item.getItemMeta().getPersistentDataContainer().has(wandKey, PersistentDataType.BYTE);
    }

    @EventHandler(priority = EventPriority.LOW)
    public void onWand(PlayerInteractEvent e) {
        if (e.getHand() != EquipmentSlot.HAND || e.getClickedBlock() == null || !isWand(e.getItem())) return;
        Player p = e.getPlayer();
        if (!p.hasPermission("sheeputil.portalwand")) return;
        boolean first;
        if (e.getAction() == Action.LEFT_CLICK_BLOCK) first = true;
        else if (e.getAction() == Action.RIGHT_CLICK_BLOCK) first = false;
        else return;
        e.setCancelled(true);
        Block b = e.getClickedBlock();
        int[] pos = {b.getX(), b.getY(), b.getZ()};
        String world = b.getWorld().getName();
        Selection old = selections.get(p.getUniqueId());
        if (old != null && !old.world().equals(world)) old = null;
        Selection sel = first ? new Selection(world, pos, old == null ? null : old.pos2())
                : new Selection(world, old == null ? null : old.pos1(), pos);
        selections.put(p.getUniqueId(), sel);
        msg.send(p, first ? "portals.pos1" : "portals.pos2", "x", pos[0], "y", pos[1], "z", pos[2],
                "size", sel.pos1() != null && sel.pos2() != null ? volume(sel) + " blocks" : "pick the other corner");
    }

    private static int volume(Selection s) {
        return (Math.abs(s.pos1()[0] - s.pos2()[0]) + 1) * (Math.abs(s.pos1()[1] - s.pos2()[1]) + 1)
                * (Math.abs(s.pos1()[2] - s.pos2()[2]) + 1);
    }

    // ------------------------------------------------------------------ commands

    @Override
    public boolean onCommand(@NotNull CommandSender sender, @NotNull Command cmd, @NotNull String label, String @NotNull [] args) {
        String sub = args.length == 0 ? "" : args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "list" -> list(sender);
            case "delete", "remove" -> delete(sender, args);
            case "set", "create" -> {
                if (sender instanceof Player p) create(p, args);
                else msg.send(sender, "general.players-only");
            }
            case "" -> {
                if (!(sender instanceof Player p)) {
                    msg.send(sender, "general.players-only");
                    return true;
                }
                if (!p.getInventory().addItem(wand()).isEmpty()) p.getWorld().dropItem(p.getLocation(), wand());
                msg.send(p, "portals.wand-given");
            }
            default -> msg.send(sender, "portals.usage");
        }
        return true;
    }

    private void create(Player p, String[] args) {
        if (args.length < 3) {
            msg.send(p, "portals.usage");
            return;
        }
        Type type = switch (args[1].toLowerCase(Locale.ROOT)) {
            case "nether" -> Type.NETHER;
            case "end" -> Type.END;
            default -> null;
        };
        if (type == null) {
            msg.send(p, "portals.usage");
            return;
        }
        Selection sel = selections.get(p.getUniqueId());
        if (sel == null || sel.pos1() == null || sel.pos2() == null) {
            msg.send(p, "portals.no-selection");
            return;
        }
        World world = Bukkit.getWorld(sel.world());
        if (world == null) {
            msg.send(p, "portals.no-selection");
            return;
        }
        int max = plugin.getConfig().getInt("portals.max-blocks", 1000);
        if (volume(sel) > max) {
            msg.send(p, "portals.too-big", "size", volume(sel), "max", max);
            return;
        }
        String command = String.join(" ", Arrays.copyOfRange(args, 2, args.length)).trim();
        if (command.startsWith("/")) command = command.substring(1);
        int x1 = Math.min(sel.pos1()[0], sel.pos2()[0]), x2 = Math.max(sel.pos1()[0], sel.pos2()[0]);
        int y1 = Math.min(sel.pos1()[1], sel.pos2()[1]), y2 = Math.max(sel.pos1()[1], sel.pos2()[1]);
        int z1 = Math.min(sel.pos1()[2], sel.pos2()[2]), z2 = Math.max(sel.pos1()[2], sel.pos2()[2]);
        // don't overlap another portal
        for (Portal other : portals.values()) {
            if (other.world().equals(world.getName()) && x1 <= other.x2() && x2 >= other.x1()
                    && y1 <= other.y2() && y2 >= other.y1() && z1 <= other.z2() && z2 >= other.z1()) {
                msg.send(p, "portals.overlap", "portal", other.name());
                return;
            }
        }
        int n = 1;
        while (portals.containsKey("portal" + n)) n++;
        Portal portal = new Portal("portal" + n, world.getName(), x1, y1, z1, x2, y2, z2, type, command);
        int filled = fill(world, portal);
        if (filled == 0) {
            msg.send(p, "portals.nothing-to-fill");
            return;
        }
        portals.put(portal.name(), portal);
        save();
        msg.send(p, "portals.created", "portal", portal.name(), "type", args[1].toLowerCase(Locale.ROOT),
                "blocks", filled, "command", command);
    }

    /** Puts portal blocks in the empty (air / water) blocks of the area. */
    private int fill(World world, Portal p) {
        BlockData data = p.material().createBlockData();
        if (data instanceof Orientable o) {
            // a nether portal faces along the long side of the area
            o.setAxis(p.x2() - p.x1() >= p.z2() - p.z1() ? Axis.X : Axis.Z);
        }
        int count = 0;
        for (int x = p.x1(); x <= p.x2(); x++) {
            for (int y = p.y1(); y <= p.y2(); y++) {
                for (int z = p.z1(); z <= p.z2(); z++) {
                    Block b = world.getBlockAt(x, y, z);
                    Material m = b.getType();
                    if (m.isAir() || m == Material.WATER || m == Material.NETHER_PORTAL || m == Material.END_PORTAL) {
                        b.setBlockData(data, false); // no physics, or the portal would break without a frame
                        count++;
                    }
                }
            }
        }
        return count;
    }

    private void clear(Portal p) {
        World world = Bukkit.getWorld(p.world());
        if (world == null) return;
        for (int x = p.x1(); x <= p.x2(); x++) {
            for (int y = p.y1(); y <= p.y2(); y++) {
                for (int z = p.z1(); z <= p.z2(); z++) {
                    Block b = world.getBlockAt(x, y, z);
                    if (b.getType() == p.material()) b.setType(Material.AIR, false);
                }
            }
        }
    }

    private void delete(CommandSender sender, String[] args) {
        Portal portal;
        if (args.length >= 2) {
            portal = portals.get(args[1].toLowerCase(Locale.ROOT));
        } else if (sender instanceof Player p) {
            portal = portalAt(p.getLocation().getBlock());
            if (portal == null) portal = portalAt(p.getEyeLocation().getBlock());
        } else {
            portal = null;
        }
        if (portal == null) {
            msg.send(sender, "portals.not-found");
            return;
        }
        portals.remove(portal.name().toLowerCase(Locale.ROOT));
        clear(portal);
        save();
        msg.send(sender, "portals.deleted", "portal", portal.name());
    }

    private void list(CommandSender sender) {
        if (portals.isEmpty()) {
            msg.send(sender, "portals.none");
            return;
        }
        msg.send(sender, "portals.list-header", "count", portals.size());
        for (Portal p : portals.values()) {
            sender.sendMessage(msg.get("portals.list-entry", "portal", p.name(), "type", p.type().name().toLowerCase(Locale.ROOT),
                    "world", p.world(), "x", (p.x1() + p.x2()) / 2, "y", p.y1(), "z", (p.z1() + p.z2()) / 2, "command", p.command()));
        }
    }

    @Override
    public List<String> onTabComplete(@NotNull CommandSender sender, @NotNull Command cmd, @NotNull String label, String @NotNull [] args) {
        if (args.length == 1) return Cmds.filter(List.of("set", "list", "delete"), args[0]);
        if (args.length == 2 && args[0].equalsIgnoreCase("set")) return Cmds.filter(List.of("nether", "end"), args[1]);
        if (args.length == 2 && args[0].equalsIgnoreCase("delete")) {
            List<String> names = new ArrayList<>();
            for (Portal p : portals.values()) names.add(p.name());
            return Cmds.filter(names, args[1]);
        }
        if (args.length == 3 && args[0].equalsIgnoreCase("set")) return Cmds.filter(List.of("rtp", "spawn", "warp ", "console:"), args[2]);
        return List.of();
    }

    // ------------------------------------------------------------------ walking in

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onMove(PlayerMoveEvent e) {
        if (portals.isEmpty() || !e.hasChangedBlock()) return;
        Player p = e.getPlayer();
        Block feet = e.getTo().getBlock();
        Portal portal = portalAt(feet);
        if (portal == null) portal = portalAt(feet.getRelative(0, 1, 0));
        if (portal == null) {
            inside.remove(p.getUniqueId());
            return;
        }
        if (portal.name().equals(inside.put(p.getUniqueId(), portal.name()))) return; // still in the same portal
        long cooldown = plugin.getConfig().getLong("portals.cooldown-seconds", 3) * 1000L;
        Long last = lastUse.get(p.getUniqueId());
        if (last != null && System.currentTimeMillis() - last < cooldown) return;
        lastUse.put(p.getUniqueId(), System.currentTimeMillis());
        Portal used = portal;
        plugin.later(1, () -> run(p, used));
    }

    private void run(Player p, Portal portal) {
        if (!p.isOnline() || portal.command().isBlank()) return;
        String command = portal.command().replace("{player}", p.getName()).replace("{world}", p.getWorld().getName());
        if (plugin.getConfig().getBoolean("portals.skip-teleport-warmup", true)) plugin.teleports().skipNextWarmup(p);
        if (command.regionMatches(true, 0, "console:", 0, 8)) {
            Bukkit.dispatchCommand(Bukkit.getConsoleSender(), command.substring(8).trim());
        } else {
            p.performCommand(command);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        UUID id = e.getPlayer().getUniqueId();
        inside.remove(id);
        lastUse.remove(id);
        selections.remove(id);
    }

    // ------------------------------------------------------------------ stop vanilla portal behaviour

    private boolean isOurs(Block b) {
        Material m = b.getType();
        return (m == Material.NETHER_PORTAL || m == Material.END_PORTAL) && portalAt(b) != null;
    }

    /** Stops the vanilla nether / end teleport (and the nether portal timer) inside command portals. */
    @EventHandler(ignoreCancelled = true)
    public void onInside(EntityInsideBlockEvent e) {
        if (!portals.isEmpty() && isOurs(e.getBlock())) e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onPortal(PlayerPortalEvent e) {
        if (portals.isEmpty()) return;
        Location from = e.getFrom();
        if (portalAt(from.getBlock()) != null || portalAt(from.getBlock().getRelative(0, 1, 0)) != null) e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onEntityPortal(EntityPortalEvent e) {
        if (!portals.isEmpty() && portalAt(e.getFrom().getBlock()) != null) e.setCancelled(true);
    }

    /** Portal blocks without a frame would break on the next block update. */
    @EventHandler(ignoreCancelled = true)
    public void onPhysics(BlockPhysicsEvent e) {
        if (!portals.isEmpty() && isOurs(e.getBlock())) e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) {
        if (portals.isEmpty() || !isOurs(e.getBlock())) return;
        e.setCancelled(true);
        if (e.getPlayer().hasPermission("sheeputil.portalwand")) {
            e.getPlayer().sendMessage(msg.get("portals.break-hint", "portal", portalAt(e.getBlock()).name()));
        }
    }

}
