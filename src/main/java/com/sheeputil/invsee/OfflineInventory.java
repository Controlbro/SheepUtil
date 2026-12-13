package com.sheeputil.invsee;

import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.inventory.ItemStack;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Reads and writes the inventory of an offline player straight from their player data file.
 * Only the inventory and armour/offhand are touched; every other tag is written back byte-for-byte.
 * Slot numbering follows PlayerInventory: 0-8 hotbar, 9-35 main, 36 boots, 37 legs, 38 chest, 39 helmet, 40 offhand.
 */
public class OfflineInventory {

    public static final int SLOTS = 41;
    private static final String[] EQUIPMENT_KEYS = {"feet", "legs", "chest", "head", "offhand"};

    public final UUID uuid;
    public final File file;
    public final Map<String, Object> root;
    public final int dataVersion;
    public final ItemStack[] items = new ItemStack[SLOTS];
    public final boolean[] unreadable = new boolean[SLOTS];
    private final Map<String, Object>[] raw;
    private final List<Object> otherInventoryEntries = new ArrayList<>();
    public final String readOnlyReason;

    @SuppressWarnings("unchecked")
    private OfflineInventory(UUID uuid, File file, Map<String, Object> root) {
        this.uuid = uuid;
        this.file = file;
        this.root = root;
        this.raw = new Map[SLOTS];
        Object dv = root.get("DataVersion");
        this.dataVersion = dv instanceof Number n ? n.intValue() : -1;
        @SuppressWarnings("deprecation")
        int current = Bukkit.getUnsafe().getDataVersion();
        if (dataVersion != current) {
            readOnlyReason = "Saved with an older Minecraft version (data " + dataVersion + ", server " + current
                    + "). The player must log in once before their inventory can be edited offline.";
        } else {
            readOnlyReason = null;
        }

        if (root.get("Inventory") instanceof Nbt.NbtList inv) {
            for (Object o : inv.items) {
                if (!(o instanceof Map<?, ?> m) || !(m.get("Slot") instanceof Number slotNum)) {
                    otherInventoryEntries.add(o);
                    continue;
                }
                int slot = slotNum.byteValue();
                int mapped = switch (slot) {
                    case 100 -> 36;
                    case 101 -> 37;
                    case 102 -> 38;
                    case 103 -> 39;
                    case -106 -> 40;
                    default -> slot >= 0 && slot <= 35 ? slot : -1;
                };
                if (mapped < 0) {
                    otherInventoryEntries.add(o);
                    continue;
                }
                put(mapped, (Map<String, Object>) m);
            }
        }
        if (root.get("equipment") instanceof Map<?, ?> eq) {
            for (int i = 0; i < EQUIPMENT_KEYS.length; i++) {
                if (eq.get(EQUIPMENT_KEYS[i]) instanceof Map<?, ?> m) put(36 + i, (Map<String, Object>) m);
            }
        }
    }

    private void put(int slot, Map<String, Object> nbt) {
        raw[slot] = nbt;
        try {
            Map<String, Object> copy = new LinkedHashMap<>(nbt);
            copy.remove("Slot");
            copy.put("DataVersion", dataVersion);
            items[slot] = ItemStack.deserializeBytes(Nbt.writeCompressed(copy));
        } catch (Throwable t) {
            items[slot] = null;
            unreadable[slot] = true;
        }
    }

    public boolean readOnly() {
        return readOnlyReason != null;
    }

    /** Finds the player data file in the main world (supports old and new folder layouts). */
    public static File find(UUID uuid) {
        List<File> roots = new ArrayList<>();
        if (!Bukkit.getWorlds().isEmpty()) {
            World main = Bukkit.getWorlds().getFirst();
            File f = main.getWorldFolder();
            for (int i = 0; i < 4 && f != null; i++, f = f.getParentFile()) roots.add(f);
            roots.add(new File(Bukkit.getWorldContainer(), main.getName()));
        }
        roots.add(Bukkit.getWorldContainer());
        for (File r : roots) {
            for (String sub : new String[]{"players/data", "playerdata"}) {
                File candidate = new File(new File(r, sub), uuid + ".dat");
                if (candidate.isFile()) return candidate;
            }
        }
        return null;
    }

    /** Loads the file (call off the main thread). Returns null if the player has no saved data. */
    public static OfflineInventory load(UUID uuid) throws IOException {
        File f = find(uuid);
        if (f == null) return null;
        try (InputStream in = new FileInputStream(f)) {
            return new OfflineInventory(uuid, f, Nbt.readCompressed(in));
        }
    }

    /**
     * Writes the new contents. A timestamped backup of the old file is kept first; the new file is written to a
     * temp file and moved into place so a crash can never leave a half-written player file.
     */
    @SuppressWarnings("unchecked")
    public void save(ItemStack[] newItems, File backupDir) throws IOException {
        if (readOnly()) throw new IOException("Inventory is read-only: " + readOnlyReason);
        Nbt.NbtList inv = new Nbt.NbtList((byte) 10);
        inv.items.addAll(otherInventoryEntries);
        for (int s = 0; s <= 35; s++) {
            Map<String, Object> nbt;
            if (unreadable[s]) {
                nbt = raw[s];
            } else {
                ItemStack it = newItems[s];
                if (it == null || it.isEmpty()) continue;
                nbt = toNbt(it);
            }
            Map<String, Object> withSlot = new LinkedHashMap<>();
            withSlot.put("Slot", (byte) s);
            for (Map.Entry<String, Object> e : nbt.entrySet()) if (!e.getKey().equals("Slot")) withSlot.put(e.getKey(), e.getValue());
            inv.items.add(withSlot);
        }
        if (inv.items.isEmpty()) inv.elementType = 0;

        Map<String, Object> equipment = root.get("equipment") instanceof Map<?, ?> eq
                ? new LinkedHashMap<>((Map<String, Object>) eq) : new LinkedHashMap<>();
        for (int i = 0; i < EQUIPMENT_KEYS.length; i++) {
            int s = 36 + i;
            if (unreadable[s]) continue; // untouched
            ItemStack it = newItems[s];
            if (it == null || it.isEmpty()) equipment.remove(EQUIPMENT_KEYS[i]);
            else equipment.put(EQUIPMENT_KEYS[i], toNbt(it));
        }

        Map<String, Object> newRoot = new LinkedHashMap<>(root);
        newRoot.put("Inventory", inv);
        if (equipment.isEmpty()) newRoot.remove("equipment");
        else newRoot.put("equipment", equipment);

        // backup
        if (!backupDir.exists() && !backupDir.mkdirs()) throw new IOException("Cannot create " + backupDir);
        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss").format(new Date());
        Files.copy(file.toPath(), new File(backupDir, uuid + "-" + stamp + ".dat").toPath(), StandardCopyOption.REPLACE_EXISTING);

        // atomic write
        File tmp = new File(file.getParentFile(), uuid + ".dat.sheeputil-tmp");
        try (OutputStream out = new FileOutputStream(tmp)) {
            Nbt.writeCompressed(newRoot, out);
        }
        // verify the written file can be read back before replacing the original
        try (InputStream in = new FileInputStream(tmp)) {
            Nbt.readCompressed(in);
        }
        try {
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static Map<String, Object> toNbt(ItemStack item) throws IOException {
        Map<String, Object> m = Nbt.readCompressed(item.serializeAsBytes());
        m.remove("DataVersion");
        return m;
    }
}
