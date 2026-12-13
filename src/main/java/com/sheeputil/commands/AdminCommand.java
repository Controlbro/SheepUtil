package com.sheeputil.commands;

import com.sheeputil.SheepUtil;
import com.sheeputil.jobs.JobManager;
import com.sheeputil.util.Cmds;
import com.sheeputil.util.Fmt;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/** /sheeputil reload | job release <id> | job refund <id> */
public class AdminCommand implements CommandExecutor, TabCompleter {

    private final SheepUtil plugin;

    public AdminCommand(SheepUtil plugin) {
        this.plugin = plugin;
    }

    @Override
    @SuppressWarnings("deprecation")
    public boolean onCommand(@NotNull CommandSender sender, @NotNull Command cmd, @NotNull String label, String @NotNull [] args) {
        String sub = args.length == 0 ? "help" : args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "reload" -> {
                plugin.reloadEverything();
                plugin.msg().send(sender, "admin.reloaded");
            }
            case "job" -> {
                if (args.length < 3) {
                    plugin.msg().send(sender, "admin.usage-job");
                    return true;
                }
                int id = Cmds.parseInt(args[2], -1);
                Consumer<JobManager.Offer> done = o -> {
                    if (o == null) plugin.msg().send(sender, "admin.job-not-found", "id", args[2]);
                    else plugin.msg().send(sender, "admin.job-done", "id", o.id(), "status", o.status().name(),
                            "amount", Fmt.money(o.amount()), "worker", o.workerName(), "employer", o.employerName());
                };
                switch (args[1].toLowerCase(Locale.ROOT)) {
                    case "release", "pay" -> plugin.jobs().adminRelease(id, done);
                    case "refund" -> plugin.jobs().adminRefund(id, done);
                    default -> plugin.msg().send(sender, "admin.usage-job");
                }
            }
            case "website", "web" -> {
                plugin.website().status().forEach(line -> sender.sendMessage(com.sheeputil.util.Msg.parse(line)));
                if (plugin.website().enabled()) {
                    plugin.website().resetWarning();
                    org.bukkit.Bukkit.getScheduler().runTaskAsynchronously(plugin, plugin.website()::poll);
                    plugin.msg().send(sender, "admin.website-checking");
                }
            }
            case "interest" -> {
                plugin.economy().payInterest();
                plugin.msg().send(sender, "admin.interest-paid", "rate",
                        String.format("%.6f%%", plugin.economy().ratePerPayout() * 100));
            }
            default -> plugin.msg().send(sender, "admin.help", "version", plugin.getDescription().getVersion());
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(@NotNull CommandSender sender, @NotNull Command cmd, @NotNull String label, String @NotNull [] args) {
        if (args.length == 1) return Cmds.filter(List.of("reload", "job", "interest", "website"), args[0]);
        if (args.length == 2 && args[0].equalsIgnoreCase("job")) return Cmds.filter(List.of("release", "refund"), args[1]);
        return List.of();
    }
}
