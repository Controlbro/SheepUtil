package com.sheeputil.bank;

import com.sheeputil.gui.Menu;
import com.sheeputil.util.Cmds;
import com.sheeputil.util.Fmt;
import com.sheeputil.util.Items;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.List;

/** Buy diamonds back with money: quick amount buttons plus a custom amount. */
public class WithdrawMenu extends Menu {

    private final Player player;
    private boolean busy;

    public WithdrawMenu(Player p) {
        this.player = p;
        create(36, plugin.msg().get("gui.withdraw.title"));
        render();
    }

    private double price() {
        return plugin.getConfig().getDouble("bank.buy-price", 1000);
    }

    private void render() {
        clear();
        fillEmpty();
        double price = price();
        double balance = plugin.economy().cached(player);
        List<Integer> amounts = plugin.getConfig().getIntegerList("bank.withdraw-amounts");
        if (amounts.isEmpty()) amounts = List.of(1, 8, 16, 32, 64);
        int[] slots = {10, 11, 12, 13, 14, 15, 16};
        for (int i = 0; i < Math.min(amounts.size(), slots.length); i++) {
            int n = Math.max(1, Math.min(2304, amounts.get(i)));
            ItemStack item = Items.button("gui.withdraw.amount", Material.DIAMOND, "diamonds", n, "cost", Fmt.money(n * price));
            item.setAmount(Math.min(64, n));
            set(slots[i], item, e -> buy(n));
        }
        int affordable = (int) Math.min(2304, Math.floor(balance / price));
        set(22, Items.button("gui.withdraw.custom", Material.OAK_SIGN, "max", affordable), e -> {
            click(player);
            plugin.chatInput().prompt(player, plugin.msg().get("bank.prompt-amount", "max", affordable), text -> {
                int n = Cmds.parseInt(text.trim(), -1);
                if (n <= 0 || n > 2304) {
                    plugin.msg().send(player, "general.invalid-amount", "input", text);
                } else {
                    buy(n);
                }
                new WithdrawMenu(player).open(player);
            }, () -> new WithdrawMenu(player).open(player));
        });
        set(27, Items.button("gui.withdraw.back", Material.ARROW), e -> {
            click(player);
            switchTo(player, new BankMenu(player));
        });
        set(31, Items.headButton(player.getUniqueId(), player.getName(), "gui.withdraw.balance",
                "balance", Fmt.money(balance), "price", Fmt.money(price)));
    }

    private void buy(int diamonds) {
        if (busy) return;
        double cost = diamonds * price();
        busy = true;
        plugin.economy().withdraw(player.getUniqueId(), cost, ok -> {
            busy = false;
            if (!ok) {
                error(player);
                plugin.msg().send(player, "bank.insufficient", "amount", Fmt.money(cost));
                return;
            }
            int left = diamonds;
            boolean dropped = false;
            while (left > 0) {
                int stack = Math.min(64, left);
                left -= stack;
                for (ItemStack overflow : player.getInventory().addItem(new ItemStack(Material.DIAMOND, stack)).values()) {
                    player.getWorld().dropItemNaturally(player.getLocation(), overflow);
                    dropped = true;
                }
            }
            success(player);
            plugin.msg().send(player, "bank.withdrew", "diamonds", diamonds, "amount", Fmt.money(cost),
                    "balance", Fmt.money(plugin.economy().cached(player)));
            if (dropped) plugin.msg().send(player, "bank.inventory-full");
            if (player.getOpenInventory().getTopInventory() == inventory) render();
        });
    }
}
