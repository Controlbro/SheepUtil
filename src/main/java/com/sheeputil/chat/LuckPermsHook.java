package com.sheeputil.chat;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.lang.reflect.Method;
import java.util.logging.Logger;

/**
 * Reads prefix / suffix / primary group from LuckPerms (if installed) without a compile-time dependency.
 * LuckPerms' cached meta data is safe to read from the async chat thread.
 */
public final class LuckPermsHook {

    private final Logger log;
    private boolean tried;
    private Object adapter;
    private Method getMetaData;
    private Method getPrefix;
    private Method getSuffix;
    private Method getPrimaryGroup;

    public LuckPermsHook(Logger log) {
        this.log = log;
    }

    private synchronized boolean ready() {
        if (tried) return adapter != null;
        if (!Bukkit.getPluginManager().isPluginEnabled("LuckPerms")) return false; // try again later
        tried = true;
        try {
            ClassLoader cl = Bukkit.getPluginManager().getPlugin("LuckPerms").getClass().getClassLoader();
            Class<?> provider = Class.forName("net.luckperms.api.LuckPermsProvider", true, cl);
            Class<?> api = Class.forName("net.luckperms.api.LuckPerms", true, cl);
            Class<?> playerAdapter = Class.forName("net.luckperms.api.platform.PlayerAdapter", true, cl);
            Class<?> meta = Class.forName("net.luckperms.api.cacheddata.CachedMetaData", true, cl);
            Object lp = provider.getMethod("get").invoke(null);
            adapter = api.getMethod("getPlayerAdapter", Class.class).invoke(lp, Player.class);
            getMetaData = playerAdapter.getMethod("getMetaData", Object.class);
            getPrefix = meta.getMethod("getPrefix");
            getSuffix = meta.getMethod("getSuffix");
            getPrimaryGroup = meta.getMethod("getPrimaryGroup");
            log.info("Chat: using prefixes and suffixes from LuckPerms.");
            return true;
        } catch (Throwable t) {
            adapter = null;
            log.warning("Chat: could not read LuckPerms prefixes (" + t + "). Use %luckperms_prefix% with PlaceholderAPI instead.");
            return false;
        }
    }

    private String read(Player p, Method m) {
        if (!ready()) return "";
        try {
            Object data = getMetaData.invoke(adapter, p);
            Object value = m.invoke(data);
            return value == null ? "" : value.toString();
        } catch (Throwable t) {
            return "";
        }
    }

    public String prefix(Player p) {
        return read(p, getPrefix);
    }

    public String suffix(Player p) {
        return read(p, getSuffix);
    }

    public String group(Player p) {
        return read(p, getPrimaryGroup);
    }
}
