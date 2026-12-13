package com.sheeputil.rtp;

import com.sheeputil.SheepUtil;
import com.sheeputil.util.Fmt;
import com.sheeputil.util.Msg;
import org.bukkit.Bukkit;
import org.bukkit.HeightMap;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Consumer;

/** /rtp - random safe location in the overworld, never in oceans/rivers or on lava. */
public class RtpManager implements CommandExecutor {

    private final SheepUtil plugin;
    private final Msg msg;
    private final Map<UUID, Long> cooldowns = new HashMap<>();
    private final Set<UUID> searching = new HashSet<>();

    public RtpManager(SheepUtil plugin) {
        this.plugin = plugin;
        this.msg = plugin.msg();
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender, @NotNull Command cmd, @NotNull String label, String @NotNull [] args) {
        if (!(sender instanceof Player p)) {
            msg.send(sender, "general.players-only");
            return true;
        }
        FileConfiguration cfg = plugin.getConfig();
        World world = Bukkit.getWorld(cfg.getString("rtp.world", "world"));
        if (world == null) {
            for (World w : Bukkit.getWorlds()) {
                if (w.getEnvironment() == World.Environment.NORMAL) {
                    world = w;
                    break;
                }
            }
        }
        if (world == null || world.getEnvironment() != World.Environment.NORMAL) {
            msg.send(p, "rtp.no-world");
            return true;
        }
        if (searching.contains(p.getUniqueId())) {
            msg.send(p, "rtp.already-searching");
            return true;
        }
        boolean bypass = p.hasPermission("sheeputil.rtp.bypass");
        long cd = cfg.getLong("rtp.cooldown-seconds", 300) * 1000L;
        Long last = cooldowns.get(p.getUniqueId());
        if (!bypass && last != null && System.currentTimeMillis() - last < cd) {
            msg.send(p, "rtp.cooldown", "time", Fmt.time(cd - (System.currentTimeMillis() - last)));
            return true;
        }
        double cost = bypass ? 0 : cfg.getDouble("rtp.cost", 0);
        if (cost > 0 && plugin.economy().cached(p) < cost) {
            msg.send(p, "economy.insufficient", "amount", Fmt.money(cost));
            return true;
        }
        searching.add(p.getUniqueId());
        msg.send(p, "rtp.searching");
        World w = world;
        search(w, 0, loc -> {
            searching.remove(p.getUniqueId());
            if (!p.isOnline()) return;
            if (loc == null) {
                msg.send(p, "rtp.failed");
                return;
            }
            Runnable go = () -> {
                cooldowns.put(p.getUniqueId(), System.currentTimeMillis());
                plugin.teleports().teleport(p, loc, () -> msg.send(p, "rtp.teleported",
                        "x", loc.getBlockX(), "y", loc.getBlockY(), "z", loc.getBlockZ()));
            };
            if (cost > 0) {
                plugin.economy().withdraw(p.getUniqueId(), cost, ok -> {
                    if (ok) go.run();
                    else msg.send(p, "economy.insufficient", "amount", Fmt.money(cost));
                });
            } else {
                go.run();
            }
        });
        return true;
    }

    private void search(World world, int attempt, Consumer<Location> done) {
        FileConfiguration cfg = plugin.getConfig();
        if (attempt >= Math.max(1, cfg.getInt("rtp.max-attempts", 25))) {
            done.accept(null);
            return;
        }
        ThreadLocalRandom r = ThreadLocalRandom.current();
        int min = Math.max(0, cfg.getInt("rtp.min-radius", 300));
        int max = Math.max(min + 1, cfg.getInt("rtp.max-radius", 5000));
        Location center = cfg.getBoolean("rtp.center-on-spawn", true) ? world.getSpawnLocation() : new Location(world, 0, 0, 0);
        double angle = r.nextDouble() * Math.PI * 2;
        double dist = min + r.nextDouble() * (max - min);
        int x = (int) (center.getX() + Math.cos(angle) * dist);
        int z = (int) (center.getZ() + Math.sin(angle) * dist);
        if (!world.getWorldBorder().isInside(new Location(world, x, 64, z))) {
            plugin.later(1, () -> search(world, attempt + 1, done));
            return;
        }
        world.getChunkAtAsync(x >> 4, z >> 4).whenComplete((chunk, err) -> plugin.sync(() -> {
            Location safe = err == null ? check(world, x, z) : null;
            if (safe != null) done.accept(safe);
            else search(world, attempt + 1, done);
        }));
    }

    @SuppressWarnings("deprecation")
    private Location check(World world, int x, int z) {
        FileConfiguration cfg = plugin.getConfig();
        Block top = world.getHighestBlockAt(x, z, HeightMap.MOTION_BLOCKING_NO_LEAVES);
        if (top.getY() <= world.getMinHeight() + 1 || top.getY() >= world.getMaxHeight() - 3) return null;
        Material type = top.getType();
        if (top.isLiquid() || !type.isSolid()) return null;
        List<String> unsafe = cfg.getStringList("rtp.unsafe-blocks");
        for (String u : unsafe) if (type.name().equalsIgnoreCase(u)) return null;
        String biome = world.getBiome(x, top.getY(), z).getKey().getKey().toLowerCase(Locale.ROOT);
        for (String b : cfg.getStringList("rtp.blocked-biomes")) {
            if (biome.contains(b.toLowerCase(Locale.ROOT))) return null;
        }
        Block feet = top.getRelative(0, 1, 0);
        Block head = top.getRelative(0, 2, 0);
        if (!feet.isPassable() || !head.isPassable() || feet.isLiquid() || head.isLiquid()) return null;
        for (String u : unsafe) {
            if (feet.getType().name().equalsIgnoreCase(u)) return null;
        }
        Location loc = top.getLocation().add(0.5, 1, 0.5);
        loc.setYaw(ThreadLocalRandom.current().nextFloat() * 360f);
        return loc;
    }
}
