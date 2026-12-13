package com.sheeputil.punish;

import com.sheeputil.util.Fmt;

import java.util.Locale;

public record Punishment(int id, Type type, String uuid, String name, String ip, String reason, String staff,
                         long created, long expires, boolean active) {

    public enum Type {
        BAN, TEMPBAN, IPBAN, TEMPIPBAN, MUTE, TEMPMUTE, KICK, WARN;

        public boolean isBan() {
            return this == BAN || this == TEMPBAN;
        }

        public boolean isIpBan() {
            return this == IPBAN || this == TEMPIPBAN;
        }

        public boolean isMute() {
            return this == MUTE || this == TEMPMUTE;
        }

        public String key() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    public boolean permanent() {
        return expires < 0;
    }

    public boolean expired() {
        return !permanent() && expires <= System.currentTimeMillis();
    }

    /** Placeholders for messages. */
    public Object[] placeholders() {
        return new Object[]{
                "id", id,
                "player", name == null ? (ip == null ? "?" : ip) : name,
                "reason", reason == null ? "" : reason,
                "staff", staff == null ? "Console" : staff,
                "date", Fmt.date(created),
                "expires", permanent() ? "Never" : Fmt.date(expires),
                "duration", permanent() ? "Permanent" : Fmt.time(expires - System.currentTimeMillis()),
                "type", type.key()
        };
    }
}
