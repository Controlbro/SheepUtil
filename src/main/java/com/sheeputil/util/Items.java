package com.sheeputil.util;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.SkullMeta;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Small helpers for building GUI items. */
public final class Items {

    private Items() {
    }

    public static Component noItalic(Component c) {
        return c.decorationIfAbsent(TextDecoration.ITALIC, TextDecoration.State.FALSE);
    }

    public static ItemStack item(Material material, Component name, List<Component> lore) {
        ItemStack item = new ItemStack(material);
        item.editMeta(meta -> {
            if (name != null) meta.displayName(noItalic(name));
            if (lore != null && !lore.isEmpty()) {
                List<Component> l = new ArrayList<>(lore.size());
                for (Component c : lore) l.add(noItalic(c));
                meta.lore(l);
            }
            meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES, ItemFlag.HIDE_ENCHANTS);
        });
        return item;
    }

    /**
     * Builds a button from messages.yml: reads {path}.name, {path}.lore and optionally {path}.material.
     */
    public static ItemStack button(String path, Material def, Object... kv) {
        Msg m = Msg.get();
        Material mat = Material.matchMaterial(m.rawOr(path + ".material", def.name()));
        if (mat == null || !mat.isItem() || mat.isAir()) mat = def;
        return item(mat, m.get(path + ".name", kv), m.list(path + ".lore", kv));
    }

    public static ItemStack head(UUID uuid, String name, Component display, List<Component> lore) {
        ItemStack item = item(Material.PLAYER_HEAD, display, lore);
        item.editMeta(SkullMeta.class, meta -> meta.setPlayerProfile(Bukkit.createProfile(uuid, name)));
        return item;
    }

    public static ItemStack headButton(UUID uuid, String name, String path, Object... kv) {
        Msg m = Msg.get();
        return head(uuid, name, m.get(path + ".name", kv), m.list(path + ".lore", kv));
    }

    public static ItemStack filler() {
        return item(Material.GRAY_STAINED_GLASS_PANE, Component.text(" "), null);
    }

    public static ItemStack filler(Material material) {
        return item(material, Component.text(" "), null);
    }
}
