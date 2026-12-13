package com.sheeputil.gui;

import com.sheeputil.SheepUtil;
import com.sheeputil.util.Items;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.NotNull;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Consumer;

/** Base class for every chest GUI. By default all clicks are cancelled and routed to button actions. */
public abstract class Menu implements InventoryHolder {

    protected final SheepUtil plugin = SheepUtil.get();
    protected Inventory inventory;
    private final Map<Integer, Consumer<InventoryClickEvent>> actions = new HashMap<>();

    protected void create(int size, Component title) {
        inventory = Bukkit.createInventory(this, size, title);
    }

    @Override
    public @NotNull Inventory getInventory() {
        return inventory;
    }

    protected void set(int slot, ItemStack item, Consumer<InventoryClickEvent> action) {
        inventory.setItem(slot, item);
        if (action == null) actions.remove(slot);
        else actions.put(slot, action);
    }

    protected void set(int slot, ItemStack item) {
        set(slot, item, null);
    }

    protected void clear() {
        inventory.clear();
        actions.clear();
    }

    protected void fillEmpty() {
        ItemStack filler = Items.filler();
        for (int i = 0; i < inventory.getSize(); i++) {
            ItemStack it = inventory.getItem(i);
            if (it == null || it.getType().isAir()) inventory.setItem(i, filler);
        }
    }

    protected void fillRow(int row) {
        ItemStack filler = Items.filler();
        for (int i = row * 9; i < row * 9 + 9; i++) inventory.setItem(i, filler);
    }

    public void open(Player p) {
        p.openInventory(inventory);
    }

    /** Opens another menu on the next tick (safe to call from click handlers). */
    protected void switchTo(Player p, Menu other) {
        plugin.later(1, () -> {
            if (p.isOnline()) other.open(p);
        });
    }

    protected void closeLater(Player p) {
        plugin.later(1, p::closeInventory);
    }

    protected static void click(Player p) {
        p.playSound(p.getLocation(), Sound.UI_BUTTON_CLICK, 0.6f, 1f);
    }

    protected static void error(Player p) {
        p.playSound(p.getLocation(), Sound.ENTITY_VILLAGER_NO, 0.7f, 1f);
    }

    protected static void success(Player p) {
        p.playSound(p.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.7f, 1.2f);
    }

    public void onClick(InventoryClickEvent e) {
        e.setCancelled(true);
        if (e.getClickedInventory() != inventory) return;
        Consumer<InventoryClickEvent> action = actions.get(e.getSlot());
        if (action != null) action.accept(e);
    }

    public void onDrag(InventoryDragEvent e) {
        e.setCancelled(true);
    }

    public void onClose(InventoryCloseEvent e) {
    }
}
