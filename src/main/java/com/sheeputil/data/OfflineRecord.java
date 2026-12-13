package com.sheeputil.data;

import java.util.UUID;

/** A row from the players table (or a snapshot of an online player). */
public record OfflineRecord(UUID uuid, String name, String ip, long playtime, double balance, long lastJoin) {
}
