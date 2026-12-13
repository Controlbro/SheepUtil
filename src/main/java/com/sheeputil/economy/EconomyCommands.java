package com.sheeputil.economy;

import com.sheeputil.SheepUtil;
import com.sheeputil.util.Cmds;
import com.sheeputil.util.Fmt;
import com.sheeputil.util.Msg;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.Locale;

/** /balance, /pay, /baltop, /eco */
public class EconomyCommands implements CommandExecutor, TabCompleter {

    private final SheepUtil plugin;
    private final Msg msg;
    private final EconomyManager eco;

    public EconomyCommands(SheepUtil plugin) {
        this.plugin = plugin;
        this.msg = plugin.msg();
        this.eco = plugin.economy();
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender, @NotNull Command cmd, @NotNull String label, String @NotNull [] args) {
        switch (cmd.getName().toLowerCase(Locale.ROOT)) {
            case "balance" -> balance(sender, args);
            case "pay" -> pay(sender, args);
            case "baltop" -> baltop(sender, args.length > 0 ? Math.max(1, Cmds.parseInt(args[0], 1)) : 1);
            case "eco" -> admin(sender, args);
            default -> {
                return false;
            }
        }
        return true;
    }

    private void balance(CommandSender sender, String[] args) {
        if (args.length == 0) {
            if (!(sender instanceof Player p)) {
                msg.send(sender, "economy.usage-balance");
                return;
            }
            eco.balance(p.getUniqueId(), bal -> msg.send(p, "economy.balance", "balance", Fmt.money(bal == null ? 0 : bal)));
            return;
        }
        if (!sender.hasPermission("sheeputil.balance.others")) {
            msg.send(sender, "general.no-permission");
            return;
        }
        plugin.players().resolve(args[0], rec -> {
            if (rec == null) {
                msg.send(sender, "general.player-never-joined", "player", args[0]);
                return;
            }
            eco.balance(rec.uuid(), bal -> msg.send(sender, "economy.balance-other", "player", rec.name(),
                    "balance", Fmt.money(bal == null ? 0 : bal)));
        });
    }

    private void pay(CommandSender sender, String[] args) {
        if (!(sender instanceof Player p)) {
            msg.send(sender, "general.players-only");
            return;
        }
        if (args.length < 2) {
            msg.send(p, "economy.usage-pay");
            return;
        }
        double amount = Fmt.parseAmount(args[1]);
        double min = plugin.getConfig().getDouble("economy.min-pay", 1);
        if (amount <= 0) {
            msg.send(p, "general.invalid-amount", "input", args[1]);
            return;
        }
        if (amount < min) {
            msg.send(p, "economy.pay-minimum", "amount", Fmt.money(min));
            return;
        }
        plugin.players().resolve(args[0], rec -> {
            if (rec == null) {
                msg.send(p, "general.player-never-joined", "player", args[0]);
                return;
            }
            if (rec.uuid().equals(p.getUniqueId())) {
                msg.send(p, "economy.pay-self");
                return;
            }
            eco.transfer(p.getUniqueId(), rec.uuid(), amount, result -> {
                switch (result) {
                    case OK -> {
                        msg.send(p, "economy.paid", "player", rec.name(), "amount", Fmt.money(amount));
                        Player target = Bukkit.getPlayer(rec.uuid());
                        if (target != null) msg.send(target, "economy.received", "player", p.getName(), "amount", Fmt.money(amount));
                    }
                    case INSUFFICIENT -> msg.send(p, "economy.insufficient", "amount", Fmt.money(amount));
                    case NO_ACCOUNT -> msg.send(p, "general.player-never-joined", "player", rec.name());
                    case ERROR -> msg.send(p, "general.database-error");
                }
            });
        });
    }

    private void baltop(CommandSender sender, int page) {
        int size = Math.max(1, plugin.getConfig().getInt("economy.baltop-size", 10));
        int offset = (page - 1) * size;
        eco.top(size, offset, list -> {
            msg.send(sender, "economy.baltop-header", "page", page);
            if (list.isEmpty()) {
                msg.send(sender, "economy.baltop-empty");
                return;
            }
            for (int i = 0; i < list.size(); i++) {
                EconomyManager.TopEntry e = list.get(i);
                msg.send(sender, "economy.baltop-entry", "rank", offset + i + 1, "player", e.name(), "balance", Fmt.money(e.balance()));
            }
        });
    }

    private void admin(CommandSender sender, String[] args) {
        if (args.length < 2) {
            msg.send(sender, "economy.usage-eco");
            return;
        }
        String action = args[0].toLowerCase(Locale.ROOT);
        double amount;
        if (action.equals("reset")) {
            amount = plugin.getConfig().getDouble("economy.starting-balance", 500);
        } else {
            if (args.length < 3) {
                msg.send(sender, "economy.usage-eco");
                return;
            }
            amount = action.equals("set") && args[2].equals("0") ? 0 : Fmt.parseAmount(args[2]);
            if (amount < 0) {
                msg.send(sender, "general.invalid-amount", "input", args[2]);
                return;
            }
        }
        double amt = amount;
        plugin.players().resolve(args[1], rec -> {
            if (rec == null) {
                msg.send(sender, "general.player-never-joined", "player", args[1]);
                return;
            }
            java.util.function.Consumer<Boolean> done = ok -> {
                if (!ok) {
                    msg.send(sender, action.equals("take") ? "economy.eco-take-failed" : "general.database-error",
                            "player", rec.name());
                    return;
                }
                eco.balance(rec.uuid(), bal -> msg.send(sender, "economy.eco-done", "player", rec.name(),
                        "balance", Fmt.money(bal == null ? 0 : bal)));
            };
            switch (action) {
                case "give" -> eco.deposit(rec.uuid(), amt, done);
                case "take" -> eco.withdraw(rec.uuid(), amt, done);
                case "set", "reset" -> eco.set(rec.uuid(), amt, done);
                default -> msg.send(sender, "economy.usage-eco");
            }
        });
    }

    @Override
    public List<String> onTabComplete(@NotNull CommandSender sender, @NotNull Command cmd, @NotNull String label, String @NotNull [] args) {
        String name = cmd.getName().toLowerCase(Locale.ROOT);
        if (name.equals("eco")) {
            if (args.length == 1) return Cmds.filter(List.of("give", "take", "set", "reset"), args[0]);
            if (args.length == 2) return Cmds.filter(plugin.onlineNames(), args[1]);
            return List.of();
        }
        if ((name.equals("pay") || name.equals("balance")) && args.length == 1) return Cmds.filter(plugin.onlineNames(), args[0]);
        return List.of();
    }
}
