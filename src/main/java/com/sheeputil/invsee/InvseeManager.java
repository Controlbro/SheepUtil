package com.sheeputil.invsee;

import com.sheeputil.SheepUtil;
import com.sheeputil.util.Cmds;
import com.sheeputil.util.Msg;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.NotNull;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;

/** /invsee <player> - online and offline inventory editing without losing items. */
public class InvseeManager implements Listener, CommandExecutor, TabCompleter {

    private final SheepUtil plugin;
    private final Msg msg;
    /** target uuid -> session (only one session per target, so two staff can't fight over the same items) */
    private final Map<UUID, InvseeSession> sessions = new ConcurrentHashMap<>();
    /** targets whose offline file is currently being loaded */
    private final Set<UUID> loading = ConcurrentHashMap.newKeySet();

    public InvseeManager(SheepUtil plugin) {
        this.plugin = plugin;
        this.msg = plugin.msg();
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender, @NotNull Command cmd, @NotNull String label, String @NotNull [] args) {
        if (!(sender instanceof Player admin)) {
            msg.send(sender, "general.players-only");
            return true;
        }
        if (args.length == 0) {
            msg.send(admin, "invsee.usage");
            return true;
        }
        boolean canEdit = admin.hasPermission("sheeputil.invsee.edit");
        Player target = Bukkit.getPlayerExact(args[0]);
        if (target != null) {
            openOnline(admin, target, canEdit);
            return true;
        }
        if (!admin.hasPermission("sheeputil.invsee.offline")) {
            msg.send(admin, "general.player-not-online", "player", args[0]);
            return true;
        }
        plugin.db().async(c -> plugin.players().findByName(c, args[0]), rec -> {
            UUID uuid;
            String name;
            if (rec != null) {
                uuid = rec.uuid();
                name = rec.name();
            } else {
                OfflinePlayer cached = Bukkit.getOfflinePlayerIfCached(args[0]);
                if (cached == null) {
                    msg.send(admin, "general.player-never-joined", "player", args[0]);
                    return;
                }
                uuid = cached.getUniqueId();
                name = cached.getName() == null ? args[0] : cached.getName();
            }
            openOffline(admin, uuid, name, canEdit);
        });
        return true;
    }

    private void openOnline(Player admin, Player target, boolean canEdit) {
        if (target.equals(admin)) {
            msg.send(admin, "invsee.self");
            return;
        }
        InvseeSession existing = sessions.get(target.getUniqueId());
        if (existing != null && !existing.closed) {
            msg.send(admin, "invsee.busy", "player", target.getName(), "staff", existing.admin.getName());
            return;
        }
        InvseeSession s = new InvseeSession(this, admin, target, canEdit);
        sessions.put(target.getUniqueId(), s);
        s.open(admin);
    }

    private void openOffline(Player admin, UUID uuid, String name, boolean canEdit) {
        Player nowOnline = Bukkit.getPlayer(uuid);
        if (nowOnline != null) {
            openOnline(admin, nowOnline, canEdit);
            return;
        }
        InvseeSession existing = sessions.get(uuid);
        if ((existing != null && !existing.closed) || !loading.add(uuid)) {
            msg.send(admin, "invsee.busy", "player", name, "staff", existing == null ? "?" : existing.admin.getName());
            return;
        }
        msg.send(admin, "invsee.loading", "player", name);
        CompletableFuture.supplyAsync(() -> {
            try {
                return OfflineInventory.load(uuid);
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        }).whenComplete((data, err) -> plugin.sync(() -> {
            loading.remove(uuid);
            if (!admin.isOnline()) return;
            if (err != null) {
                plugin.getLogger().log(Level.WARNING, "Could not read player data for " + name, err);
                msg.send(admin, "invsee.read-failed", "player", name);
                return;
            }
            if (data == null) {
                msg.send(admin, "invsee.no-data", "player", name);
                return;
            }
            Player joined = Bukkit.getPlayer(uuid);
            if (joined != null) { // logged in while we were reading - use the live inventory instead
                openOnline(admin, joined, canEdit);
                return;
            }
            InvseeSession s = new InvseeSession(this, admin, name, data, canEdit);
            sessions.put(uuid, s);
            if (data.readOnly()) msg.send(admin, "invsee.read-only", "reason", data.readOnlyReason);
            s.open(admin);
        }));
    }

    void remove(InvseeSession s) {
        sessions.remove(s.targetId, s);
    }

    /** Writes an offline session back to disk. Called once when the window closes. */
    void saveOffline(InvseeSession s) {
        if (!s.canEdit || !s.changedFromOriginal()) return;
        Player joined = Bukkit.getPlayer(s.targetId);
        if (joined != null) {
            // the player got in anyway (should be blocked) - apply the admin's edits to the live inventory
            s.applyToJoinedPlayer(joined);
            msg.send(s.admin, "invsee.saved-live", "player", s.targetName);
            return;
        }
        try {
            s.offline.save(s.contents(), new File(plugin.getDataFolder(), "invsee-backups"));
            msg.send(s.admin, "invsee.saved", "player", s.targetName);
        } catch (Throwable t) {
            plugin.getLogger().log(Level.SEVERE, "Could not save offline inventory of " + s.targetName, t);
            File rec = writeRecovery(s);
            msg.send(s.admin, "invsee.save-failed", "player", s.targetName, "file", rec == null ? "-" : rec.getName());
        }
    }

    /** If saving fails, dump the edited contents to a YAML file so nothing is lost. */
    private File writeRecovery(InvseeSession s) {
        try {
            File dir = new File(plugin.getDataFolder(), "invsee-backups");
            dir.mkdirs();
            File f = new File(dir, "recovery-" + s.targetId + "-" + System.currentTimeMillis() + ".yml");
            YamlConfiguration y = new YamlConfiguration();
            y.set("player", s.targetName);
            y.set("uuid", s.targetId.toString());
            for (Map.Entry<Integer, ItemStack> e : s.snapshotForRecovery().entrySet()) y.set("slot-" + e.getKey(), e.getValue());
            y.save(f);
            return f;
        } catch (Exception e) {
            plugin.getLogger().log(Level.SEVERE, "Could not write invsee recovery file", e);
            return null;
        }
    }

    public void tick() {
        if (sessions.isEmpty()) return;
        for (InvseeSession s : sessions.values()) {
            if (!s.closed && !s.isOffline()) s.sync();
        }
    }

    public void closeAll() {
        for (InvseeSession s : new ArrayList<>(sessions.values())) {
            s.finish();
            if (s.admin.isOnline()) s.admin.closeInventory();
        }
        sessions.clear();
    }

    /** Block a player from joining while staff are editing their offline file. */
    @EventHandler(priority = EventPriority.HIGHEST)
    public void onPreLogin(AsyncPlayerPreLoginEvent e) {
        if (e.getLoginResult() != AsyncPlayerPreLoginEvent.Result.ALLOWED) return;
        InvseeSession s = sessions.get(e.getUniqueId());
        if ((s != null && s.isOffline() && !s.closed) || loading.contains(e.getUniqueId())) {
            e.disallow(AsyncPlayerPreLoginEvent.Result.KICK_OTHER, msg.get("invsee.login-blocked"));
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onJoin(PlayerJoinEvent e) {
        InvseeSession s = sessions.get(e.getPlayer().getUniqueId());
        if (s != null && s.isOffline() && !s.closed) {
            // got past the login check (race) - push the admin's edits to the live player and close the window
            s.closed = true;
            if (s.canEdit && s.changedFromOriginal()) s.applyToJoinedPlayer(e.getPlayer());
            remove(s);
            if (s.admin.isOnline()) {
                s.admin.closeInventory();
                msg.send(s.admin, "invsee.target-joined", "player", s.targetName);
            }
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onQuit(PlayerQuitEvent e) {
        UUID id = e.getPlayer().getUniqueId();
        // the target left: push final changes before the server saves their file
        InvseeSession s = sessions.get(id);
        if (s != null && !s.isOffline()) {
            s.sync();
            s.closed = true;
            remove(s);
            if (s.admin.isOnline()) {
                s.admin.closeInventory();
                msg.send(s.admin, "invsee.target-left", "player", s.targetName);
            }
        }
        // an admin left: their window closes (InventoryCloseEvent) and saves; make sure anyway
        for (InvseeSession other : new ArrayList<>(sessions.values())) {
            if (other.admin.getUniqueId().equals(id)) other.finish();
        }
    }

    @Override
    public List<String> onTabComplete(@NotNull CommandSender sender, @NotNull Command cmd, @NotNull String label, String @NotNull [] args) {
        if (args.length == 1) return Cmds.filter(Bukkit.getOnlinePlayers().stream().map(Player::getName).toList(), args[0]);
        return List.of();
    }
}
