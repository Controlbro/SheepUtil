package com.sheeputil.bank;

import com.sheeputil.gui.Menu;
import com.sheeputil.util.Fmt;
import com.sheeputil.util.Items;
import org.bukkit.Material;
import org.bukkit.entity.Player;

/** Main bank screen: two big buttons, deposit diamonds or withdraw diamonds. */
public class BankMenu extends Menu {

    public BankMenu(Player p) {
        create(27, plugin.msg().get("gui.bank.title"));
        double sell = plugin.getConfig().getDouble("bank.sell-price", 1000);
        double buy = plugin.getConfig().getDouble("bank.buy-price", 1000);
        fillEmpty();
        set(11, Items.button("gui.bank.deposit", Material.DIAMOND, "price", Fmt.money(sell)), e -> {
            click(p);
            switchTo(p, new DepositMenu(p));
        });
        set(13, Items.headButton(p.getUniqueId(), p.getName(), "gui.bank.info",
                "balance", Fmt.money(plugin.economy().cached(p)),
                "rate", String.format("%.2f", plugin.getConfig().getDouble("interest.annual-rate-percent", 4.5))));
        set(15, Items.button("gui.bank.withdraw", Material.EMERALD, "price", Fmt.money(buy)), e -> {
            click(p);
            switchTo(p, new WithdrawMenu(p));
        });
    }
}
