package com.sheeputil.bank;

import com.sheeputil.SheepUtil;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;

/** /bank (/shop, /sell) */
public class BankCommand implements CommandExecutor {

    private final SheepUtil plugin;

    public BankCommand(SheepUtil plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender, @NotNull Command cmd, @NotNull String label, String @NotNull [] args) {
        if (!(sender instanceof Player p)) {
            plugin.msg().send(sender, "general.players-only");
            return true;
        }
        if (args.length > 0 && (args[0].equalsIgnoreCase("deposit") || args[0].equalsIgnoreCase("sell"))) {
            new DepositMenu(p).open(p);
        } else if (args.length > 0 && (args[0].equalsIgnoreCase("withdraw") || args[0].equalsIgnoreCase("buy"))) {
            new WithdrawMenu(p).open(p);
        } else {
            new BankMenu(p).open(p);
        }
        return true;
    }
}
