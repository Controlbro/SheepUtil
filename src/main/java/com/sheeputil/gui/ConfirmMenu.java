package com.sheeputil.gui;

import com.sheeputil.util.Items;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

/** Simple yes / no menu. */
public class ConfirmMenu extends Menu {

    private boolean answered;

    public ConfirmMenu(Component title, ItemStack info, Component yesName, java.util.List<Component> yesLore,
                       Runnable onYes, Runnable onNo) {
        create(27, title);
        fillEmpty();
        set(13, info);
        set(11, Items.item(Material.LIME_CONCRETE, yesName, yesLore), e -> {
            Player p = (Player) e.getWhoClicked();
            if (answered) return;
            answered = true;
            click(p);
            plugin.later(1, () -> {
                p.closeInventory();
                onYes.run();
            });
        });
        set(15, Items.button("gui.confirm.cancel", Material.RED_CONCRETE), e -> {
            Player p = (Player) e.getWhoClicked();
            if (answered) return;
            answered = true;
            click(p);
            plugin.later(1, () -> {
                p.closeInventory();
                if (onNo != null) onNo.run();
            });
        });
    }
}
