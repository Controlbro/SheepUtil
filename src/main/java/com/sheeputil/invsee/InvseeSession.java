package com.sheeputil.invsee;

import com.sheeputil.gui.Menu;
import com.sheeputil.util.Items;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;

import java.util.Map;
import java.util.UUID;

/**
 * An /invsee window. Layout (54 slots):
 * rows 0-2 = main inventory (slots 9-35), row 3 = hotbar (0-8),
 * row 4 = helmet, chest, legs, boots, offhand, then locked filler; row 5 = locked filler.
 *
 * Online targets are kept in sync both ways every tick with a 3-way merge (admin change / player change / both),
 * so nothing is ever overwritten silently. Offline targets are edited in memory and written to their player file
 * when the window closes (with a backup).
 */
public class InvseeSession extends Menu {

    static final int[] GUI_TO_PLAYER = new int[54];
    static final int[] PLAYER_TO_GUI = new int[OfflineInventory.SLOTS];

    static {
        for (int g = 0; g < 54; g++) GUI_TO_PLAYER[g] = -1;
        for (int g = 0; g <= 26; g++) GUI_TO_PLAYER[g] = g + 9;
        for (int g = 27; g <= 35; g++) GUI_TO_PLAYER[g] = g - 27;
        GUI_TO_PLAYER[36] = 39; // helmet
        GUI_TO_PLAYER[37] = 38; // chestplate
        GUI_TO_PLAYER[38] = 37; // leggings
        GUI_TO_PLAYER[39] = 36; // boots
        GUI_TO_PLAYER[40] = 40; // offhand
        for (int g = 0; g < 54; g++) if (GUI_TO_PLAYER[g] >= 0) PLAYER_TO_GUI[GUI_TO_PLAYER[g]] = g;
    }

    private final InvseeManager manager;
    final UUID targetId;
    final String targetName;
    final Player admin;
    final boolean canEdit;
    private Player target;                 // online mode
    final OfflineInventory offline;        // offline mode
    private final ItemStack[] last = new ItemStack[OfflineInventory.SLOTS];
    private final ItemStack[] original = new ItemStack[OfflineInventory.SLOTS];
    boolean closed;

    /** Online session. */
    InvseeSession(InvseeManager manager, Player admin, Player target, boolean canEdit) {
        this.manager = manager;
        this.admin = admin;
        this.target = target;
        this.targetId = target.getUniqueId();
        this.targetName = target.getName();
        this.offline = null;
        this.canEdit = canEdit;
        create(54, plugin.msg().get(canEdit ? "invsee.title-edit" : "invsee.title-view", "player", targetName));
        decorate();
        PlayerInventory pi = target.getInventory();
        for (int s = 0; s < OfflineInventory.SLOTS; s++) {
            ItemStack it = norm(pi.getItem(s));
            inventory.setItem(PLAYER_TO_GUI[s], copy(it));
            last[s] = copy(it);
        }
    }

    /** Offline session. */
    InvseeSession(InvseeManager manager, Player admin, String targetName, OfflineInventory data, boolean canEdit) {
        this.manager = manager;
        this.admin = admin;
        this.targetId = data.uuid;
        this.targetName = targetName;
        this.offline = data;
        this.canEdit = canEdit && !data.readOnly();
        create(54, plugin.msg().get(this.canEdit ? "invsee.title-offline" : "invsee.title-view", "player", targetName));
        decorate();
        for (int s = 0; s < OfflineInventory.SLOTS; s++) {
            int g = PLAYER_TO_GUI[s];
            if (data.unreadable[s]) {
                inventory.setItem(g, Items.button("invsee.unreadable", Material.BARRIER));
            } else {
                inventory.setItem(g, copy(data.items[s]));
                original[s] = copy(data.items[s]);
            }
        }
    }

    private void decorate() {
        for (int g = 41; g < 54; g++) inventory.setItem(g, Items.filler(Material.BLACK_STAINED_GLASS_PANE));
        inventory.setItem(44, Items.button("invsee.armor-label", Material.ARMOR_STAND));
        inventory.setItem(49, Items.button(offline != null ? "invsee.info-offline" : "invsee.info-online",
                Material.BOOK, "player", targetName));
    }

    boolean isOffline() {
        return offline != null;
    }

    private boolean locked(int guiSlot) {
        int ps = guiSlot >= 0 && guiSlot < 54 ? GUI_TO_PLAYER[guiSlot] : -1;
        return ps < 0 || (offline != null && offline.unreadable[ps]);
    }

    @Override
    public void onClick(InventoryClickEvent e) {
        if (!canEdit || closed) {
            e.setCancelled(true);
            return;
        }
        InventoryAction action = e.getAction();
        if (action == InventoryAction.COLLECT_TO_CURSOR || action == InventoryAction.UNKNOWN) {
            e.setCancelled(true);
            return;
        }
        // Locked slots (filler / unreadable) are never empty, so shift-clicks from the admin's inventory can't land there.
        if (e.getClickedInventory() == inventory && locked(e.getSlot())) e.setCancelled(true);
    }

    @Override
    public void onDrag(InventoryDragEvent e) {
        if (!canEdit || closed) {
            e.setCancelled(true);
            return;
        }
        for (int raw : e.getRawSlots()) {
            if (raw < 54 && locked(raw)) {
                e.setCancelled(true);
                return;
            }
        }
    }

    @Override
    public void onClose(InventoryCloseEvent e) {
        if (closed) return;
        finish();
    }

    /** Final sync / save. Safe to call more than once. */
    void finish() {
        if (closed) return;
        closed = true;
        if (offline == null) {
            if (target != null && target.isOnline()) sync();
        } else {
            manager.saveOffline(this);
        }
        manager.remove(this);
    }

    // ------------------------------------------------------------------ online sync

    /** 3-way merge between the GUI, the live inventory and the last synced state. */
    void sync() {
        if (target == null || !target.isOnline()) return;
        PlayerInventory pi = target.getInventory();
        for (int s = 0; s < OfflineInventory.SLOTS; s++) {
            int g = PLAYER_TO_GUI[s];
            ItemStack gui = norm(inventory.getItem(g));
            ItemStack live = norm(pi.getItem(s));
            ItemStack prev = last[s];
            boolean guiChanged = !same(gui, prev);
            boolean liveChanged = !same(live, prev);
            if (guiChanged && !liveChanged) {
                pi.setItem(s, copy(gui));
                last[s] = copy(gui);
            } else if (!guiChanged && liveChanged) {
                inventory.setItem(g, copy(live));
                last[s] = copy(live);
            } else if (guiChanged) {
                if (!same(gui, live)) {
                    // both changed the same slot in the same tick: keep the admin's item in the slot and give the
                    // player's item back to them instead of deleting it
                    pi.setItem(s, copy(gui));
                    if (live != null) {
                        for (ItemStack left : pi.addItem(live).values()) {
                            target.getWorld().dropItemNaturally(target.getLocation(), left);
                        }
                    }
                }
                last[s] = copy(gui);
            }
        }
    }

    /** Target just logged in while an offline session was open: apply only the admin's changes to the live player. */
    void applyToJoinedPlayer(Player joined) {
        PlayerInventory pi = joined.getInventory();
        for (int s = 0; s < OfflineInventory.SLOTS; s++) {
            if (offline.unreadable[s]) continue;
            ItemStack gui = norm(inventory.getItem(PLAYER_TO_GUI[s]));
            if (!same(gui, original[s])) pi.setItem(s, copy(gui));
        }
    }

    /** Current GUI contents in player-slot order. */
    ItemStack[] contents() {
        ItemStack[] out = new ItemStack[OfflineInventory.SLOTS];
        for (int s = 0; s < OfflineInventory.SLOTS; s++) {
            out[s] = offline != null && offline.unreadable[s] ? null : copy(norm(inventory.getItem(PLAYER_TO_GUI[s])));
        }
        return out;
    }

    boolean changedFromOriginal() {
        for (int s = 0; s < OfflineInventory.SLOTS; s++) {
            if (offline != null && offline.unreadable[s]) continue;
            if (!same(norm(inventory.getItem(PLAYER_TO_GUI[s])), original[s])) return true;
        }
        return false;
    }

    Map<Integer, ItemStack> snapshotForRecovery() {
        Map<Integer, ItemStack> map = new java.util.TreeMap<>();
        ItemStack[] c = contents();
        for (int i = 0; i < c.length; i++) if (c[i] != null) map.put(i, c[i]);
        return map;
    }

    private static ItemStack norm(ItemStack i) {
        return i == null || i.getType().isAir() || i.getAmount() <= 0 ? null : i;
    }

    private static ItemStack copy(ItemStack i) {
        return i == null ? null : i.clone();
    }

    private static boolean same(ItemStack a, ItemStack b) {
        if (a == null) return b == null;
        return a.equals(b);
    }
}
