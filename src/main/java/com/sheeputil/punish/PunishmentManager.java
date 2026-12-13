package com.sheeputil.punish;

import com.sheeputil.SheepUtil;
import com.sheeputil.db.Database;
import net.kyori.adventure.text.Component;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Database access for punishments. All methods taking a Connection must run on the database thread. */
public class PunishmentManager {

    private final SheepUtil plugin;
    private final Database db;

    public PunishmentManager(SheepUtil plugin) {
        this.plugin = plugin;
        this.db = plugin.db();
    }

    private Punishment read(ResultSet rs) throws SQLException {
        Punishment.Type type;
        try {
            type = Punishment.Type.valueOf(rs.getString("type"));
        } catch (IllegalArgumentException e) {
            type = Punishment.Type.WARN;
        }
        return new Punishment(rs.getInt("id"), type, rs.getString("uuid"), rs.getString("name"), rs.getString("ip"),
                rs.getString("reason"), rs.getString("staff"), rs.getLong("created"), rs.getLong("expires"),
                rs.getInt("active") == 1);
    }

    /** Active ban for this uuid or IP, or null. Safe to call from AsyncPlayerPreLoginEvent. */
    public Punishment findActiveBan(UUID uuid, String ip) throws SQLException {
        return db.now(c -> {
            try (PreparedStatement ps = c.prepareStatement("SELECT * FROM " + db.t("punishments")
                    + " WHERE active=1 AND (expires<0 OR expires>?) AND ((uuid=? AND type IN ('BAN','TEMPBAN'))"
                    + " OR (ip=? AND type IN ('IPBAN','TEMPIPBAN'))) ORDER BY id DESC LIMIT 1")) {
                ps.setLong(1, System.currentTimeMillis());
                ps.setString(2, uuid.toString());
                ps.setString(3, ip == null ? "-" : ip);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? read(rs) : null;
                }
            }
        });
    }

    public Punishment findActiveMute(Connection c, UUID uuid) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT * FROM " + db.t("punishments")
                + " WHERE active=1 AND (expires<0 OR expires>?) AND uuid=? AND type IN ('MUTE','TEMPMUTE')"
                + " ORDER BY id DESC LIMIT 1")) {
            ps.setLong(1, System.currentTimeMillis());
            ps.setString(2, uuid.toString());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? read(rs) : null;
            }
        }
    }

    public Punishment findActive(Connection c, UUID uuid, String ip, Punishment.Type... types) throws SQLException {
        StringBuilder in = new StringBuilder();
        for (Punishment.Type t : types) in.append(in.isEmpty() ? "'" : ",'").append(t.name()).append("'");
        String where = uuid != null ? "uuid=?" : "ip=?";
        try (PreparedStatement ps = c.prepareStatement("SELECT * FROM " + db.t("punishments")
                + " WHERE active=1 AND (expires<0 OR expires>?) AND " + where + " AND type IN (" + in
                + ") ORDER BY id DESC LIMIT 1")) {
            ps.setLong(1, System.currentTimeMillis());
            ps.setString(2, uuid != null ? uuid.toString() : ip);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? read(rs) : null;
            }
        }
    }

    /**
     * Deactivates existing active punishments of the same kind and inserts the new one.
     */
    public Punishment insert(Connection c, Punishment.Type type, UUID uuid, String name, String ip, String reason,
                             String staff, UUID staffUuid, long expires) throws SQLException {
        return Database.transaction(c, conn -> {
            long now = System.currentTimeMillis();
            List<String> replace = new ArrayList<>();
            if (type.isBan()) replace.add("'BAN','TEMPBAN'");
            if (type.isMute()) replace.add("'MUTE','TEMPMUTE'");
            if (type.isIpBan()) replace.add("'IPBAN','TEMPIPBAN'");
            if (!replace.isEmpty()) {
                String col = type.isIpBan() ? "ip" : "uuid";
                String val = type.isIpBan() ? ip : (uuid == null ? null : uuid.toString());
                if (val != null) {
                    try (PreparedStatement ps = conn.prepareStatement("UPDATE " + db.t("punishments")
                            + " SET active=0, removed_by=?, removed_at=? WHERE active=1 AND " + col + "=? AND type IN ("
                            + replace.getFirst() + ")")) {
                        ps.setString(1, staff + " (replaced)");
                        ps.setLong(2, now);
                        ps.setString(3, val);
                        ps.executeUpdate();
                    }
                }
            }
            boolean active = type != Punishment.Type.KICK && type != Punishment.Type.WARN;
            try (PreparedStatement ps = conn.prepareStatement("INSERT INTO " + db.t("punishments")
                    + " (type, uuid, name, ip, reason, staff, staff_uuid, created, expires, active) VALUES (?,?,?,?,?,?,?,?,?,?)",
                    Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, type.name());
                ps.setString(2, uuid == null ? null : uuid.toString());
                ps.setString(3, name);
                ps.setString(4, ip);
                ps.setString(5, reason);
                ps.setString(6, staff);
                ps.setString(7, staffUuid == null ? null : staffUuid.toString());
                ps.setLong(8, now);
                ps.setLong(9, expires);
                ps.setInt(10, active ? 1 : 0);
                ps.executeUpdate();
                int id = 0;
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    if (keys.next()) id = keys.getInt(1);
                }
                return new Punishment(id, type, uuid == null ? null : uuid.toString(), name, ip, reason, staff, now,
                        expires, active);
            }
        });
    }

    /** Lifts active punishments. Returns how many were removed. */
    public int remove(Connection c, UUID uuid, String ip, String staff, Punishment.Type... types) throws SQLException {
        StringBuilder in = new StringBuilder();
        for (Punishment.Type t : types) in.append(in.isEmpty() ? "'" : ",'").append(t.name()).append("'");
        String where = uuid != null ? "uuid=?" : "ip=?";
        try (PreparedStatement ps = c.prepareStatement("UPDATE " + db.t("punishments")
                + " SET active=0, removed_by=?, removed_at=? WHERE active=1 AND " + where + " AND type IN (" + in + ")")) {
            ps.setString(1, staff);
            ps.setLong(2, System.currentTimeMillis());
            ps.setString(3, uuid != null ? uuid.toString() : ip);
            return ps.executeUpdate();
        }
    }

    public List<Punishment> history(Connection c, UUID uuid, String ip, int limit) throws SQLException {
        List<Punishment> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT * FROM " + db.t("punishments")
                + " WHERE uuid=? OR (ip=? AND type IN ('IPBAN','TEMPIPBAN')) ORDER BY id DESC LIMIT ?")) {
            ps.setString(1, uuid.toString());
            ps.setString(2, ip == null ? "-" : ip);
            ps.setInt(3, limit);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) out.add(read(rs));
            }
        }
        return out;
    }

    /** Marks expired temp punishments inactive. */
    public void cleanupExpired() {
        long now = System.currentTimeMillis();
        db.async(c -> {
            try (PreparedStatement ps = c.prepareStatement("UPDATE " + db.t("punishments")
                    + " SET active=0, removed_by='Expired', removed_at=? WHERE active=1 AND expires>=0 AND expires<=?")) {
                ps.setLong(1, now);
                ps.setLong(2, now);
                return ps.executeUpdate();
            }
        });
    }

    /** The login / kick screen for a punishment. */
    public Component screen(Punishment p) {
        return plugin.msg().get("punishments." + p.type().key() + ".screen", p.placeholders());
    }
}
