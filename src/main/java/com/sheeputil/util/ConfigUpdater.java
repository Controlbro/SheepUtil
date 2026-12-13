package com.sheeputil.util;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Adds settings that are new in this version of the plugin to the server's config.yml / messages.yml,
 * together with their comments. Nothing the server owner changed is ever overwritten or removed.
 * A copy of the old file is kept as e.g. config.yml.backup before anything is written.
 */
public final class ConfigUpdater {

    private ConfigUpdater() {
    }

    /**
     * @param ownSections sections whose entries belong to the server owner (e.g. event presets): they are only added
     *                    when the whole section is missing, so deleted entries don't come back.
     */
    public static void update(JavaPlugin plugin, String fileName, Set<String> ownSections) {
        Logger log = plugin.getLogger();
        File file = new File(plugin.getDataFolder(), fileName);
        if (!file.exists()) {
            plugin.saveResource(fileName, false);
            return;
        }
        YamlConfiguration defaults = new YamlConfiguration();
        try (InputStream in = plugin.getResource(fileName)) {
            if (in == null) return;
            defaults.load(new InputStreamReader(in, StandardCharsets.UTF_8));
        } catch (IOException | InvalidConfigurationException e) {
            log.log(Level.WARNING, "Could not read the default " + fileName, e);
            return;
        }
        YamlConfiguration current = new YamlConfiguration();
        current.options().parseComments(true);
        try {
            current.load(file);
        } catch (IOException | InvalidConfigurationException e) {
            // Never overwrite a file we can't read - the owner probably has a typo in it.
            log.warning("Could not update " + fileName + " because it has an error: " + e.getMessage());
            log.warning("Fix the file (check spaces / quotes on the line mentioned above) - nothing was changed.");
            return;
        }

        List<String> added = addMissing(defaults, current, ownSections);
        if (added.isEmpty()) return;

        try {
            Files.copy(file.toPath(), new File(plugin.getDataFolder(), fileName + ".backup").toPath(),
                    StandardCopyOption.REPLACE_EXISTING);
            current.save(file);
            log.info("Added " + added.size() + " new setting(s) to " + fileName + ": " + String.join(", ", shorten(added))
                    + " (your old file is saved as " + fileName + ".backup)");
        } catch (IOException e) {
            log.log(Level.WARNING, "Could not save the updated " + fileName, e);
        }
    }

    /** Copies every key of defaults that is missing from current (with comments). Returns the added paths. */
    public static List<String> addMissing(YamlConfiguration defaults, YamlConfiguration current, Set<String> ownSections) {
        // only sections the owner already has are protected (new ones are added with their examples)
        Set<String> existing = new java.util.HashSet<>();
        for (String section : ownSections) if (current.contains(section, true)) existing.add(section);
        List<String> added = new ArrayList<>();
        for (String key : defaults.getKeys(true)) {
            if (current.contains(key, true)) continue;
            if (insideOwnSection(key, existing)) continue;
            Object value = defaults.get(key);
            if (value instanceof ConfigurationSection) {
                current.createSection(key); // children follow in later iterations
            } else {
                current.set(key, value);
            }
            List<String> comments = defaults.getComments(key);
            if (!comments.isEmpty()) current.setComments(key, comments);
            List<String> inline = defaults.getInlineComments(key);
            if (!inline.isEmpty()) current.setInlineComments(key, inline);
            added.add(key);
        }
        return added;
    }

    private static boolean insideOwnSection(String key, Set<String> existingOwnSections) {
        for (String section : existingOwnSections) {
            if (key.startsWith(section + ".")) return true;
        }
        return false;
    }

    /** "chat", "chat.enabled", "chat.format" -> "chat" (only the top-most new paths, for the log). */
    private static List<String> shorten(List<String> added) {
        List<String> out = new ArrayList<>();
        for (String key : added) {
            boolean child = false;
            for (String other : out) {
                if (key.startsWith(other + ".")) {
                    child = true;
                    break;
                }
            }
            if (!child) out.add(key);
        }
        return out;
    }
}
