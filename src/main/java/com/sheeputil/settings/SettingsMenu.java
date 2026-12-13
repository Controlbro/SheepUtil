package com.sheeputil.settings;

import com.sheeputil.gui.Menu;
import com.sheeputil.util.Items;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.List;

/** /settings: one place to switch PvP, keep inventory, the scoreboard and your nickname. */
public class SettingsMenu extends Menu {

    private final Player player;

    public SettingsMenu(Player p) {
        this.player = p;
        create(36, plugin.msg().get("gui.settings.title"));
        render();
    }

    private void render() {
        clear();
        Player p = player;

        // PvP
        boolean pvp = plugin.pvp().pvp(p);
        if (p.hasPermission("sheeputil.pvp")) {
            toggle(10, 19, pvp, "gui.settings.pvp", pvp ? Material.DIAMOND_SWORD : Material.WOODEN_SWORD, () -> plugin.pvp().setPvp(p, !pvp));
        }

        // Keep inventory
        boolean keep = plugin.pvp().keepInventory(p);
        if (p.hasPermission("sheeputil.keepinv")) {
            toggle(12, 21, keep, "gui.settings.keepinv", keep ? Material.TOTEM_OF_UNDYING : Material.CHEST,
                    () -> plugin.pvp().setKeepInventory(p, !keep));
        }

        // Nickname
        if (p.hasPermission("sheeputil.nick")) {
            Component nick = plugin.nicks().nickComponent(p);
            ItemStack tag = withNick(Items.button(nick == null ? "gui.settings.nick.none" : "gui.settings.nick.set",
                    Material.NAME_TAG, "player", p.getName()), nick);
            set(14, tag, e -> {
                click(p);
                if (e.getClick() == ClickType.RIGHT || e.getClick() == ClickType.SHIFT_RIGHT) {
                    if (plugin.nicks().nickComponent(p) == null) return;
                    plugin.nicks().resetOwn(p);
                    plugin.later(2, this::refresh);
                    return;
                }
                closeLater(p);
                plugin.chatInput().prompt(p, plugin.msg().get("nick.prompt"), text -> plugin.nicks().setOwn(p, text), null);
            });
            set(23, Items.button("gui.settings.nick.hint", Material.PAPER));
        }

        // Scoreboard
        boolean board = !plugin.events().isHidden(p.getUniqueId());
        if (plugin.getConfig().getBoolean("scoreboard.enabled", true)) {
            toggle(16, 25, board, "gui.settings.scoreboard", board ? Material.PAINTING : Material.ITEM_FRAME, () -> {
                boolean hidden = plugin.events().toggleHidden(p.getUniqueId());
                plugin.msg().send(p, hidden ? "events.board-hidden" : "events.board-shown");
                return true;
            });
        }

        set(31, Items.button("gui.settings.close", Material.BARRIER), e -> {
            click(p);
            closeLater(p);
        });
        fillEmpty();
    }

    @FunctionalInterface
    private interface Change {
        boolean run();
    }

    /** An icon (top) and a green/red status pane (below). Clicking either switches the setting. */
    private void toggle(int iconSlot, int statusSlot, boolean on, String path, Material icon, Change change) {
        // not ".on"/".off": YAML would read on/off keys as true/false
        String state = on ? ".enabled" : ".disabled";
        java.util.function.Consumer<org.bukkit.event.inventory.InventoryClickEvent> action = e -> {
            if (change.run()) success(player);
            else error(player);
            refresh();
        };
        set(iconSlot, Items.button(path + state, icon), action);
        set(statusSlot, Items.button("gui.settings.status" + state,
                on ? Material.LIME_STAINED_GLASS_PANE : Material.RED_STAINED_GLASS_PANE), action);
    }

    private void refresh() {
        if (player.isOnline() && player.getOpenInventory().getTopInventory() == inventory) render();
    }

    /** Replaces {nick} in the item's name and lore with the coloured nickname. */
    private static ItemStack withNick(ItemStack item, Component nick) {
        if (nick == null) return item;
        item.editMeta(meta -> {
            if (meta.displayName() != null) meta.displayName(replace(meta.displayName(), nick));
            List<Component> lore = meta.lore();
            if (lore != null) {
                List<Component> out = new ArrayList<>(lore.size());
                for (Component line : lore) out.add(replace(line, nick));
                meta.lore(out);
            }
        });
        return item;
    }

    private static Component replace(Component c, Component nick) {
        return c.replaceText(b -> b.matchLiteral("{nick}").replacement(nick));
    }
}
