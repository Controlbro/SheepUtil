package com.sheeputil.jobs;

import com.sheeputil.SheepUtil;
import com.sheeputil.util.Cmds;
import com.sheeputil.util.Fmt;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * /job                       open the job menu
 * /job post <wage> <type...> post / update a "looking for work" request
 * /job remove | offers | active
 * /hire [player]             browse workers (or jump straight to hiring one)
 * /hire hires                your hires (mark done / cancel)
 */
public class JobCommands implements CommandExecutor, TabCompleter {

    private final SheepUtil plugin;

    public JobCommands(SheepUtil plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender, @NotNull Command cmd, @NotNull String label, String @NotNull [] args) {
        if (!(sender instanceof Player p)) {
            plugin.msg().send(sender, "general.players-only");
            return true;
        }
        if (cmd.getName().equalsIgnoreCase("hire")) {
            if (args.length == 0) {
                new JobMenus.HireMenu(p, 0).open(p);
            } else if (args[0].equalsIgnoreCase("hires") || args[0].equalsIgnoreCase("my")) {
                JobMenus.MyHiresMenu.show(p);
            } else {
                Player target = Bukkit.getPlayerExact(args[0]);
                JobManager.Listing l = null;
                if (target != null) l = plugin.jobs().listing(target.getUniqueId());
                if (l == null) {
                    for (JobManager.Listing x : plugin.jobs().listings()) if (x.name().equalsIgnoreCase(args[0])) l = x;
                }
                if (l == null) plugin.msg().send(p, "jobs.not-looking", "player", args[0]);
                else if (l.uuid().equals(p.getUniqueId())) plugin.msg().send(p, "jobs.cannot-hire-self");
                else JobMenus.startHire(p, l);
            }
            return true;
        }
        String sub = args.length == 0 ? "" : args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "" -> new JobMenus.JobMenu(p).open(p);
            case "post", "create", "set" -> {
                if (args.length < 3) {
                    plugin.msg().send(p, "jobs.usage-post");
                    return true;
                }
                double wage = Fmt.parseAmount(args[1]);
                String type = String.join(" ", Arrays.copyOfRange(args, 2, args.length));
                double min = plugin.getConfig().getDouble("jobs.min-wage", 1);
                double max = plugin.getConfig().getDouble("jobs.max-wage", 1_000_000);
                int maxLen = plugin.getConfig().getInt("jobs.max-work-type-length", 32);
                if (wage <= 0) plugin.msg().send(p, "general.invalid-amount", "input", args[1]);
                else if (wage < min || wage > max) plugin.msg().send(p, "jobs.wage-range", "min", Fmt.money(min), "max", Fmt.money(max));
                else if (type.length() < 2 || type.length() > maxLen) plugin.msg().send(p, "jobs.work-type-length", "max", maxLen);
                else plugin.jobs().post(p, type, wage);
            }
            case "remove", "delete", "stop" -> plugin.msg().send(p, plugin.jobs().removeListing(p.getUniqueId()) ? "jobs.removed" : "jobs.no-listing");
            case "offers" -> JobMenus.OffersMenu.show(p);
            case "active", "work" -> JobMenus.ActiveJobsMenu.show(p);
            default -> plugin.msg().send(p, "jobs.help");
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(@NotNull CommandSender sender, @NotNull Command cmd, @NotNull String label, String @NotNull [] args) {
        if (args.length != 1) return List.of();
        if (cmd.getName().equalsIgnoreCase("hire")) {
            List<String> opts = new java.util.ArrayList<>(List.of("hires"));
            plugin.jobs().listings().forEach(l -> opts.add(l.name()));
            return Cmds.filter(opts, args[0]);
        }
        return Cmds.filter(List.of("post", "remove", "offers", "active"), args[0]);
    }
}
