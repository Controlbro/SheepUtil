package com.sheeputil.economy;

import com.sheeputil.SheepUtil;
import com.sheeputil.data.PlayerData;
import com.sheeputil.db.Database;
import com.sheeputil.util.Fmt;
import org.bukkit.Bukkit;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Balances live in the database. Every change is a single guarded SQL statement (e.g. "subtract only if the
 * balance is high enough") so money can't be duplicated or go negative. Online players' balances are cached
 * for display.
 */
public class EconomyManager {

    public enum TransferResult { OK, INSUFFICIENT, NO_ACCOUNT, ERROR }

    public record TopEntry(UUID uuid, String name, double balance) {
    }

    private final SheepUtil plugin;
    private final Database db;

    public EconomyManager(SheepUtil plugin) {
        this.plugin = plugin;
        this.db = plugin.db();
    }

    public double cached(Player p) {
        PlayerData pd = plugin.players().get(p.getUniqueId());
        return pd == null ? 0 : pd.balance;
    }

    private void updateCache(UUID uuid, Double balance) {
        if (balance == null) return;
        PlayerData pd = plugin.players().get(uuid);
        if (pd != null) pd.balance = balance;
    }

    // ------------------------------------------------------------------ SQL building blocks (database thread)

    public Double balanceSql(Connection c, UUID uuid) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT balance FROM " + db.t("players") + " WHERE uuid=?")) {
            ps.setString(1, uuid.toString());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getDouble(1) : null;
            }
        }
    }

    /** Subtracts only if the player has enough. */
    public boolean withdrawSql(Connection c, UUID uuid, double amount) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("UPDATE " + db.t("players")
                + " SET balance=balance-? WHERE uuid=? AND balance>=?")) {
            ps.setDouble(1, amount);
            ps.setString(2, uuid.toString());
            ps.setDouble(3, amount);
            boolean ok = ps.executeUpdate() == 1;
            if (ok) updateCache(uuid, balanceSql(c, uuid));
            return ok;
        }
    }

    public boolean depositSql(Connection c, UUID uuid, double amount) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("UPDATE " + db.t("players")
                + " SET balance=balance+? WHERE uuid=?")) {
            ps.setDouble(1, amount);
            ps.setString(2, uuid.toString());
            boolean ok = ps.executeUpdate() == 1;
            if (ok) updateCache(uuid, balanceSql(c, uuid));
            return ok;
        }
    }

    // ------------------------------------------------------------------ async API (callbacks on main thread)

    public void balance(UUID uuid, Consumer<Double> callback) {
        db.async(c -> balanceSql(c, uuid), callback, e -> callback.accept(null));
    }

    public void deposit(UUID uuid, double amount, Consumer<Boolean> callback) {
        double amt = Fmt.round2(amount);
        if (amt <= 0) {
            callback.accept(false);
            return;
        }
        db.async(c -> depositSql(c, uuid, amt), callback, e -> callback.accept(false));
    }

    public void withdraw(UUID uuid, double amount, Consumer<Boolean> callback) {
        double amt = Fmt.round2(amount);
        if (amt <= 0) {
            callback.accept(false);
            return;
        }
        db.async(c -> withdrawSql(c, uuid, amt), callback, e -> callback.accept(false));
    }

    public void set(UUID uuid, double amount, Consumer<Boolean> callback) {
        double amt = Math.max(0, Fmt.round2(amount));
        db.async(c -> {
            try (PreparedStatement ps = c.prepareStatement("UPDATE " + db.t("players") + " SET balance=? WHERE uuid=?")) {
                ps.setDouble(1, amt);
                ps.setString(2, uuid.toString());
                boolean ok = ps.executeUpdate() == 1;
                if (ok) updateCache(uuid, amt);
                return ok;
            }
        }, callback, e -> callback.accept(false));
    }

    public void transfer(UUID from, UUID to, double amount, Consumer<TransferResult> callback) {
        double amt = Fmt.round2(amount);
        db.async(c -> Database.transaction(c, conn -> {
            if (balanceSql(conn, to) == null) return TransferResult.NO_ACCOUNT;
            if (!withdrawSql(conn, from, amt)) return TransferResult.INSUFFICIENT;
            if (!depositSql(conn, to, amt)) throw new SQLException("Deposit failed");
            return TransferResult.OK;
        }), result -> {
            // re-read caches in case the transaction rolled back after an optimistic cache update
            if (result != TransferResult.OK) refresh(from);
            callback.accept(result);
        }, e -> {
            refresh(from);
            refresh(to);
            callback.accept(TransferResult.ERROR);
        });
    }

    public void refresh(UUID uuid) {
        if (plugin.players().get(uuid) == null) return;
        db.async(c -> balanceSql(c, uuid), bal -> updateCache(uuid, bal));
    }

    public void top(int limit, int offset, Consumer<List<TopEntry>> callback) {
        db.async(c -> {
            List<TopEntry> out = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement("SELECT uuid, name, balance FROM " + db.t("players")
                    + " ORDER BY balance DESC LIMIT ? OFFSET ?")) {
                ps.setInt(1, limit);
                ps.setInt(2, offset);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) out.add(new TopEntry(UUID.fromString(rs.getString(1)), rs.getString(2), rs.getDouble(3)));
                }
            }
            return out;
        }, callback, e -> callback.accept(List.of()));
    }

    // ------------------------------------------------------------------ interest

    /** Rate paid per payout, derived from a yearly rate (APY) so it compounds to exactly that per year. */
    public double ratePerPayout() {
        FileConfiguration cfg = plugin.getConfig();
        double apy = cfg.getDouble("interest.annual-rate-percent", 4.5) / 100.0;
        double minutes = Math.max(1, cfg.getDouble("interest.interval-minutes", 60)) * Math.max(0, cfg.getDouble("interest.time-scale", 1.0));
        return Math.pow(1 + apy, minutes / 525_600.0) - 1;
    }

    public void payInterest() {
        FileConfiguration cfg = plugin.getConfig();
        if (!cfg.getBoolean("interest.enabled", true)) return;
        double rate = ratePerPayout();
        if (rate <= 0) return;
        double min = cfg.getDouble("interest.min-balance", 100);
        double cap = cfg.getDouble("interest.max-balance", 1_000_000);
        boolean onlineOnly = cfg.getBoolean("interest.online-only", false);
        List<UUID> online = new ArrayList<>();
        for (Player p : Bukkit.getOnlinePlayers()) online.add(p.getUniqueId());
        if (onlineOnly && online.isEmpty()) return;
        Map<UUID, Double> before = new HashMap<>();
        db.async(c -> {
            for (UUID u : online) {
                Double b = balanceSql(c, u);
                if (b != null) before.put(u, b);
            }
            StringBuilder sql = new StringBuilder("UPDATE " + db.t("players") + " SET balance=(balance + "
                    + db.least() + "(balance, ?) * ?) WHERE balance>=?");
            if (onlineOnly) {
                sql.append(" AND uuid IN (");
                for (int i = 0; i < online.size(); i++) sql.append(i == 0 ? "?" : ",?");
                sql.append(")");
            }
            try (PreparedStatement ps = c.prepareStatement(sql.toString())) {
                ps.setDouble(1, cap);
                ps.setDouble(2, rate);
                ps.setDouble(3, Math.max(0.01, min));
                if (onlineOnly) for (int i = 0; i < online.size(); i++) ps.setString(4 + i, online.get(i).toString());
                ps.executeUpdate();
            }
            Map<UUID, Double> after = new HashMap<>();
            for (UUID u : online) {
                Double b = balanceSql(c, u);
                if (b != null) after.put(u, b);
            }
            return after;
        }, after -> {
            boolean notify = cfg.getBoolean("interest.notify", true);
            for (Map.Entry<UUID, Double> e : after.entrySet()) {
                updateCache(e.getKey(), e.getValue());
                double earned = e.getValue() - before.getOrDefault(e.getKey(), e.getValue());
                Player p = Bukkit.getPlayer(e.getKey());
                if (notify && p != null && earned >= 0.01) {
                    plugin.msg().send(p, "economy.interest", "amount", Fmt.money(earned), "balance", Fmt.money(e.getValue()),
                            "rate", String.format("%.2f", cfg.getDouble("interest.annual-rate-percent", 4.5)));
                }
            }
        });
    }
}
