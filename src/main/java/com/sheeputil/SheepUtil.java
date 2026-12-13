package com.sheeputil;

import com.sheeputil.bank.BankCommand;
import com.sheeputil.blackjack.BlackjackManager;
import com.sheeputil.commands.AdminCommand;
import com.sheeputil.commands.LinkCommands;
import com.sheeputil.commands.PlaytimeCommands;
import com.sheeputil.commands.VoteCommand;
import com.sheeputil.data.PlayerDataManager;
import com.sheeputil.db.Database;
import com.sheeputil.display.BoardManager;
import com.sheeputil.display.TabManager;
import com.sheeputil.economy.EconomyCommands;
import com.sheeputil.economy.EconomyManager;
import com.sheeputil.events.EventCommand;
import com.sheeputil.events.EventListener;
import com.sheeputil.events.EventManager;
import com.sheeputil.gui.ChatInput;
import com.sheeputil.gui.MenuListener;
import com.sheeputil.homes.HomeManager;
import com.sheeputil.invsee.InvseeManager;
import com.sheeputil.jobs.JobCommands;
import com.sheeputil.jobs.JobManager;
import com.sheeputil.nick.NickManager;
import com.sheeputil.papi.SheepExpansion;
import com.sheeputil.punish.PunishCommands;
import com.sheeputil.punish.PunishListener;
import com.sheeputil.punish.PunishmentManager;
import com.sheeputil.pvp.PvpManager;
import com.sheeputil.rtp.RtpManager;
import com.sheeputil.settings.SettingsMenu;
import com.sheeputil.teleport.Teleports;
import com.sheeputil.teleport.TpaManager;
import com.sheeputil.chat.ChatFormatter;
import com.sheeputil.util.ConfigUpdater;
import com.sheeputil.util.Fmt;
import com.sheeputil.util.Msg;
import com.sheeputil.vanish.VanishManager;
import com.sheeputil.web.WebsiteLink;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.PluginCommand;
import org.bukkit.command.TabCompleter;
import org.bukkit.plugin.PluginManager;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;

public final class SheepUtil extends JavaPlugin {

    private static SheepUtil instance;

    private Msg msg;
    private Database database;
    private ChatInput chatInput;
    private Teleports teleports;
    private PlayerDataManager playerData;
    private EconomyManager economy;
    private PunishmentManager punishments;
    private HomeManager homes;
    private TpaManager tpa;
    private VanishManager vanish;
    private EventManager events;
    private BoardManager board;
    private TabManager tab;
    private InvseeManager invsee;
    private JobManager jobs;
    private BlackjackManager blackjack;
    private RtpManager rtp;
    private NickManager nicks;
    private PvpManager pvp;
    private WebsiteLink website;
    private com.sheeputil.warps.WarpManager warps;
    private com.sheeputil.teleport.BackManager back;
    private com.sheeputil.portals.PortalManager portals;
    private com.sheeputil.chat.LuckPermsHook luckPerms;
    private boolean placeholderApi;

    private final List<BukkitTask> tasks = new ArrayList<>();
    private int announcementIndex;

    public static SheepUtil get() {
        return instance;
    }

    @Override
    public void onEnable() {
        instance = this;
        luckPerms = new com.sheeputil.chat.LuckPermsHook(getLogger());
        updateFiles();
        reloadConfig();
        Fmt.init(getConfig());
        msg = new Msg(this);

        database = new Database(this);
        if (!database.connect()) {
            getLogger().severe("==================================================");
            getLogger().severe(" SheepUtil could not connect to the database!");
            getLogger().severe(" Check the 'database' section of config.yml.");
            getLogger().severe("==================================================");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }

        chatInput = new ChatInput(this);
        teleports = new Teleports(this);
        playerData = new PlayerDataManager(this);
        economy = new EconomyManager(this);
        punishments = new PunishmentManager(this);
        homes = new HomeManager(this);
        tpa = new TpaManager(this);
        vanish = new VanishManager(this);
        events = new EventManager(this);
        board = new BoardManager(this);
        tab = new TabManager(this);
        invsee = new InvseeManager(this);
        jobs = new JobManager(this);
        blackjack = new BlackjackManager(this);
        rtp = new RtpManager(this);
        nicks = new NickManager(this);
        pvp = new PvpManager(this);
        website = new WebsiteLink(this);
        warps = new com.sheeputil.warps.WarpManager(this);
        back = new com.sheeputil.teleport.BackManager(this);
        portals = new com.sheeputil.portals.PortalManager(this);

        PluginManager pm = getServer().getPluginManager();
        pm.registerEvents(new MenuListener(), this);
        pm.registerEvents(chatInput, this);
        pm.registerEvents(teleports, this);
        pm.registerEvents(playerData, this);
        pm.registerEvents(new PunishListener(this), this);
        pm.registerEvents(homes, this);
        pm.registerEvents(tpa, this);
        pm.registerEvents(vanish, this);
        pm.registerEvents(new EventListener(this), this);
        pm.registerEvents(board, this);
        pm.registerEvents(tab, this);
        pm.registerEvents(invsee, this);
        pm.registerEvents(jobs, this);
        pm.registerEvents(blackjack, this);
        pm.registerEvents(nicks, this);
        pm.registerEvents(pvp, this);
        pm.registerEvents(new ChatFormatter(this), this);
        pm.registerEvents(back, this);
        pm.registerEvents(portals, this);

        registerCommands();

        if (pm.isPluginEnabled("PlaceholderAPI")) {
            try {
                new SheepExpansion(this).register();
                placeholderApi = true;
                getLogger().info("Hooked into PlaceholderAPI.");
            } catch (Throwable t) {
                getLogger().warning("Could not hook into PlaceholderAPI: " + t.getMessage());
            }
        }

        playerData.loadOnlinePlayers();
        homes.loadOnlinePlayers();
        warps.load();
        portals.load();
        vanish.restoreOnlinePlayers();
        events.load();
        jobs.load();
        startTasks();
        getLogger().info("SheepUtil enabled (" + database.type().name().toLowerCase() + " storage).");
    }

    @Override
    public void onDisable() {
        stopTasks();
        if (invsee != null) invsee.closeAll();
        if (blackjack != null) blackjack.shutdown();
        if (events != null) events.saveNow();
        if (playerData != null) playerData.saveAllNow();
        if (board != null) board.removeAll();
        if (database != null) database.shutdown();
    }

    private void registerCommands() {
        PunishCommands punish = new PunishCommands(this);
        for (String c : List.of("ban", "tempban", "ipban", "tempipban", "unban", "unbanip", "mute", "tempmute",
                "unmute", "kick", "warn", "history")) {
            register(c, punish);
        }
        register("vote", new VoteCommand(this));
        new LinkCommands(this).registerAll();
        for (String c : List.of("home", "sethome", "delhome", "homes")) register(c, homes);
        for (String c : List.of("tpa", "tpahere", "tpaccept", "tpdeny", "tpacancel")) register(c, tpa);
        register("vanish", vanish);
        PlaytimeCommands playtime = new PlaytimeCommands(this);
        register("playtime", playtime);
        register("playtop", playtime);
        register("event", new EventCommand(this));
        register("invsee", invsee);
        register("rtp", rtp);
        for (String c : List.of("warp", "warps", "setwarp", "delwarp", "spawn")) register(c, warps);
        register("back", back);
        register("portalwand", portals);
        com.sheeputil.commands.EnderChestCommand enderChest = new com.sheeputil.commands.EnderChestCommand(this);
        getServer().getPluginManager().registerEvents(enderChest, this);
        register("enderchest", enderChest);
        EconomyCommands eco = new EconomyCommands(this);
        for (String c : List.of("balance", "pay", "baltop", "eco")) register(c, eco);
        register("bank", new BankCommand(this));
        JobCommands jobCommands = new JobCommands(this);
        register("job", jobCommands);
        register("hire", jobCommands);
        register("blackjack", blackjack);
        for (String c : List.of("nick", "resetnick", "realname")) register(c, nicks);
        register("pvp", pvp);
        register("keepinv", pvp);
        register("settings", (sender, command, label, args) -> {
            if (sender instanceof Player p) new SettingsMenu(p).open(p);
            else msg.send(sender, "general.players-only");
            return true;
        });
        register("sheeputil", new AdminCommand(this));
    }

    private void register(String name, CommandExecutor executor) {
        PluginCommand command = getCommand(name);
        if (command == null) {
            getLogger().warning("Command missing from plugin.yml: " + name);
            return;
        }
        command.setExecutor(executor);
        if (executor instanceof TabCompleter completer) command.setTabCompleter(completer);
    }

    /** (Re)starts every repeating task using the current config values. */
    public void startTasks() {
        stopTasks();
        var s = Bukkit.getScheduler();
        var c = getConfig();
        tasks.add(s.runTaskTimer(this, board::tick, 20L, Math.max(1, c.getInt("scoreboard.update-ticks", 20))));
        tasks.add(s.runTaskTimer(this, tab::tick, 20L, Math.max(1, c.getInt("tab.update-ticks", 40))));
        tasks.add(s.runTaskTimer(this, invsee::tick, 1L, 1L));
        tasks.add(s.runTaskTimer(this, events::tick, 20L, 20L));
        tasks.add(s.runTaskTimer(this, vanish::tick, 40L, 40L));
        tasks.add(s.runTaskTimer(this, tpa::tick, 20L, 20L));
        long saveTicks = Math.max(1, c.getInt("playtime.save-interval-minutes", 5)) * 60L * 20L;
        tasks.add(s.runTaskTimer(this, playerData::saveAllAsync, saveTicks, saveTicks));
        tasks.add(s.runTaskTimer(this, jobs::expireOldOffers, 20L * 60, 20L * 60 * 10));
        tasks.add(s.runTaskTimer(this, punishments::cleanupExpired, 20L * 30, 20L * 60 * 30));
        if (website.enabled()) {
            tasks.add(s.runTaskTimerAsynchronously(this, website::poll, 100L, website.pollTicks()));
        }
        if (c.getBoolean("interest.enabled", true)) {
            long interestTicks = Math.max(1, c.getLong("interest.interval-minutes", 60)) * 60L * 20L;
            tasks.add(s.runTaskTimer(this, economy::payInterest, interestTicks, interestTicks));
        }
        if (c.getBoolean("announcements.enabled", true) && !c.getStringList("announcements.messages").isEmpty()) {
            long annTicks = Math.max(10, c.getLong("announcements.interval-seconds", 300)) * 20L;
            tasks.add(s.runTaskTimer(this, this::announce, annTicks, annTicks));
        }
    }

    private void stopTasks() {
        tasks.forEach(BukkitTask::cancel);
        tasks.clear();
    }

    private void announce() {
        List<String> messages = getConfig().getStringList("announcements.messages");
        if (messages.isEmpty() || Bukkit.getOnlinePlayers().isEmpty()) return;
        String text;
        if (getConfig().getBoolean("announcements.random", false)) {
            text = messages.get(ThreadLocalRandom.current().nextInt(messages.size()));
        } else {
            text = messages.get(announcementIndex++ % messages.size());
        }
        Bukkit.getOnlinePlayers().forEach(p -> p.sendMessage(Msg.parse(text)));
    }

    /** Creates config.yml / messages.yml, or adds settings that are new in this version (keeps all your values). */
    private void updateFiles() {
        if (!getDataFolder().exists()) getDataFolder().mkdirs();
        ConfigUpdater.update(this, "config.yml", Set.of("link-commands", "events.presets", "events.rewards", "chat.group-formats"));
        ConfigUpdater.update(this, "messages.yml", Set.of());
    }

    public void reloadEverything() {
        updateFiles();
        reloadConfig();
        Fmt.init(getConfig());
        msg.reload();
        nicks.clearCache();
        website.resetWarning();
        portals.load();
        Bukkit.getOnlinePlayers().forEach(nicks::apply);
        startTasks();
        board.removeAll();
    }

    /** Runs on the main thread (immediately if already there). */
    public void sync(Runnable runnable) {
        if (Bukkit.isPrimaryThread()) {
            runnable.run();
        } else if (isEnabled()) {
            Bukkit.getScheduler().runTask(this, runnable);
        }
    }

    public void later(long ticks, Runnable runnable) {
        if (isEnabled()) Bukkit.getScheduler().runTaskLater(this, runnable, ticks);
    }

    public List<String> onlineNames() {
        List<String> names = new ArrayList<>();
        Bukkit.getOnlinePlayers().forEach(p -> {
            if (vanish == null || !vanish.isVanished(p)) names.add(p.getName());
        });
        Collections.sort(names);
        return names;
    }

    public Msg msg() { return msg; }
    public Database db() { return database; }
    public ChatInput chatInput() { return chatInput; }
    public Teleports teleports() { return teleports; }
    public PlayerDataManager players() { return playerData; }
    public EconomyManager economy() { return economy; }
    public PunishmentManager punishments() { return punishments; }
    public HomeManager homes() { return homes; }
    public VanishManager vanish() { return vanish; }
    public EventManager events() { return events; }
    public InvseeManager invsee() { return invsee; }
    public JobManager jobs() { return jobs; }
    public BlackjackManager blackjack() { return blackjack; }
    public NickManager nicks() { return nicks; }
    public PvpManager pvp() { return pvp; }
    public WebsiteLink website() { return website; }
    public com.sheeputil.warps.WarpManager warps() { return warps; }
    public com.sheeputil.chat.LuckPermsHook luckPerms() { return luckPerms; }
    public boolean hasPlaceholderApi() { return placeholderApi; }
}
