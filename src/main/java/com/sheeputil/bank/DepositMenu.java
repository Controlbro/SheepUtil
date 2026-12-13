package com.sheeputil.bank;

import com.sheeputil.gui.Menu;
import com.sheeputil.util.Fmt;
import com.sheeputil.util.Items;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.List;

/**
 * Players drop diamonds (and diamond blocks) into the top 5 rows, then press Deposit (or just close the menu).
 * Anything that isn't a diamond is handed back.
 */
public class DepositMenu extends Menu {

    private static final int ITEM_SLOTS = 45;
    private static final int CONFIRM = 49;
    private static final int BACK = 45;
    private static final int TOTAL = 53;

    private final Player player;
    private boolean processed;

    public DepositMenu(Player p) {
        this.player = p;
        create(54, plugin.msg().get("gui.deposit.title"));
        fillRow(5);
        set(BACK, Items.button("gui.deposit.back", Material.ARROW), e -> {
            click(p);
            switchTo(p, new BankMenu(p));
        });
        set(CONFIRM, Items.button("gui.deposit.confirm", Material.LIME_CONCRETE,
                "price", Fmt.money(price())), e -> {
            process();
            closeLater(p);
        });
        updateTotal();
    }

    private double price() {
        return plugin.getConfig().getDouble("bank.sell-price", 1000);
    }

    private int diamondValue(ItemStack it) {
        if (it == null) return 0;
        if (it.getType() == Material.DIAMOND && plain(it)) return it.getAmount();
        if (it.getType() == Material.DIAMOND_BLOCK && plain(it) && plugin.getConfig().getBoolean("bank.accept-diamond-blocks", true)) {
            return it.getAmount() * 9;
        }
        return 0;
    }

    /** Renamed / enchanted / custom diamonds from other plugins aren't accepted. */
    private static boolean plain(ItemStack it) {
        return !it.hasItemMeta() || it.isSimilar(new ItemStack(it.getType()));
    }

    private int countDiamonds() {
        int n = 0;
        for (int i = 0; i < ITEM_SLOTS; i++) n += diamondValue(inventory.getItem(i));
        return n;
    }

    private void updateTotal() {
        int n = countDiamonds();
        set(TOTAL, Items.button("gui.deposit.total", Material.GOLD_INGOT, "diamonds", n, "value", Fmt.money(n * price())));
    }

    @Override
    public void onClick(InventoryClickEvent e) {
        if (processed) {
            e.setCancelled(true);
            return;
        }
        if (e.getAction() == InventoryAction.COLLECT_TO_CURSOR) {
            e.setCancelled(true);
            return;
        }
        if (e.getClickedInventory() == inventory && e.getSlot() >= ITEM_SLOTS) {
            super.onClick(e); // buttons
            return;
        }
        plugin.later(1, () -> {
            if (!processed) updateTotal();
        });
    }

    @Override
    public void onDrag(InventoryDragEvent e) {
        for (int raw : e.getRawSlots()) {
            if (raw >= ITEM_SLOTS && raw < 54) {
                e.setCancelled(true);
                return;
            }
        }
        plugin.later(1, () -> {
            if (!processed) updateTotal();
        });
    }

    @Override
    public void onClose(InventoryCloseEvent e) {
        process();
    }

    /** Takes the diamonds, pays the player and returns everything else. Runs once. */
    private void process() {
        if (processed) return;
        processed = true;
        int diamonds = 0;
        List<ItemStack> giveBack = new ArrayList<>();
        List<ItemStack> taken = new ArrayList<>();
        for (int i = 0; i < ITEM_SLOTS; i++) {
            ItemStack it = inventory.getItem(i);
            if (it == null || it.getType().isAir()) continue;
            int v = diamondValue(it);
            if (v > 0) {
                diamonds += v;
                taken.add(it.clone());
            } else {
                giveBack.add(it.clone());
            }
            inventory.setItem(i, null);
        }
        give(giveBack);
        if (diamonds == 0) {
            if (!giveBack.isEmpty()) plugin.msg().send(player, "bank.nothing-deposited");
            return;
        }
        double value = diamonds * price();
        int count = diamonds;
        plugin.economy().deposit(player.getUniqueId(), value, ok -> {
            if (ok) {
                success(player);
                plugin.msg().send(player, "bank.deposited", "diamonds", count, "amount", Fmt.money(value),
                        "balance", Fmt.money(plugin.economy().cached(player)));
            } else {
                // never lose diamonds: hand them back if the payment failed
                give(taken);
                plugin.msg().send(player, "bank.deposit-failed");
            }
        });
    }

    private void give(List<ItemStack> items) {
        for (ItemStack it : items) {
            for (ItemStack left : player.getInventory().addItem(it).values()) {
                player.getWorld().dropItemNaturally(player.getLocation(), left);
            }
        }
    }
}
