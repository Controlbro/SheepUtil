package com.sheeputil.data;

import com.sheeputil.punish.Punishment;

import java.util.UUID;

/** Cached data for an online player. */
public class PlayerData {

    public final UUID uuid;
    public volatile String name;
    public volatile double balance;
    public volatile long playtimeBase;
    public volatile long sessionStart;
    public volatile Punishment mute;
    public final long loadedAt = System.currentTimeMillis();

    // ---- personal settings (player_settings table)
    /** Nickname as typed with &amp; codes, or null. */
    public volatile String nick;
    public volatile boolean pvp;
    public volatile boolean keepInventory = true;
    /** Last time this player hit or was hit by another player (ms). */
    public volatile long lastCombat;

    public PlayerData(UUID uuid, String name) {
        this.uuid = uuid;
        this.name = name;
    }

    public long session() {
        return sessionStart == 0 ? 0 : System.currentTimeMillis() - sessionStart;
    }

    public long playtime() {
        return playtimeBase + session();
    }

    /** Copies the values loaded from the database into this (already cached) object. */
    public void copyLoaded(PlayerData loaded) {
        balance = loaded.balance;
        playtimeBase = loaded.playtimeBase;
        mute = loaded.mute;
        nick = loaded.nick;
        pvp = loaded.pvp;
        keepInventory = loaded.keepInventory;
    }
}
