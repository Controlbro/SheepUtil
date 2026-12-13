package com.sheeputil.db;

import com.sheeputil.SheepUtil;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.logging.Level;

/**
 * Connection pool + a single ordered worker thread for all queries so that the main thread never waits on
 * the database and money operations always happen in order.
 */
public class Database {

    public enum Type { MYSQL, SQLITE }

    @FunctionalInterface
    public interface SqlFunction<T> {
        T apply(Connection c) throws SQLException;
    }

    private final SheepUtil plugin;
    private HikariDataSource ds;
    private ExecutorService executor;
    private Type type = Type.MYSQL;
    private String prefix = "sheeputil_";

    public Database(SheepUtil plugin) {
        this.plugin = plugin;
    }

    public boolean connect() {
        ConfigurationSection c = plugin.getConfig().getConfigurationSection("database");
        if (c == null) c = new YamlConfiguration();
        type = "sqlite".equalsIgnoreCase(c.getString("type", "mysql")) ? Type.SQLITE : Type.MYSQL;
        prefix = c.getString("table-prefix", "sheeputil_").replaceAll("[^A-Za-z0-9_]", "");

        HikariConfig hc = new HikariConfig();
        hc.setPoolName("SheepUtil-Pool");
        hc.setConnectionTimeout(10_000);
        try {
            if (type == Type.MYSQL) {
                hc.setDriverClassName("com.mysql.cj.jdbc.Driver");
                hc.setJdbcUrl("jdbc:mysql://" + c.getString("host", "localhost") + ":" + c.getInt("port", 3306) + "/"
                        + c.getString("database", "minecraft") + "?useSSL=" + c.getBoolean("use-ssl", false)
                        + "&allowPublicKeyRetrieval=true&useUnicode=true&characterEncoding=utf8&serverTimezone=UTC");
                hc.setUsername(c.getString("username", "root"));
                hc.setPassword(c.getString("password", ""));
                hc.setMaximumPoolSize(Math.max(2, c.getInt("pool-size", 6)));
                hc.setMaxLifetime(1_800_000);
                hc.setKeepaliveTime(300_000);
                hc.addDataSourceProperty("cachePrepStmts", "true");
                hc.addDataSourceProperty("prepStmtCacheSize", "250");
                hc.addDataSourceProperty("prepStmtCacheSqlLimit", "2048");
                hc.addDataSourceProperty("useServerPrepStmts", "true");
                hc.addDataSourceProperty("rewriteBatchedStatements", "true");
            } else {
                File file = new File(plugin.getDataFolder(), "database.db");
                hc.setDriverClassName("org.sqlite.JDBC");
                hc.setJdbcUrl("jdbc:sqlite:" + file.getAbsolutePath());
                hc.setMaximumPoolSize(1);
                hc.setConnectionTestQuery("SELECT 1");
            }
            ds = new HikariDataSource(hc);
            createTables();
        } catch (Throwable t) {
            plugin.getLogger().log(Level.SEVERE, "Database connection failed: " + t.getMessage(), t);
            if (ds != null) ds.close();
            return false;
        }
        executor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "SheepUtil-Database");
            t.setDaemon(true);
            return t;
        });
        return true;
    }

    public Type type() {
        return type;
    }

    /** Table name with prefix. */
    public String t(String name) {
        return prefix + name;
    }

    /** SQL scalar "smaller of two values" function. */
    public String least() {
        return type == Type.MYSQL ? "LEAST" : "MIN";
    }

    /**
     * INSERT ... ON DUPLICATE KEY UPDATE / ON CONFLICT DO UPDATE.
     */
    public String upsert(String table, String[] cols, String[] keys, String[] updates) {
        StringBuilder sb = new StringBuilder("INSERT INTO ").append(t(table)).append(" (")
                .append(String.join(",", cols)).append(") VALUES (");
        for (int i = 0; i < cols.length; i++) sb.append(i == 0 ? "?" : ",?");
        sb.append(") ");
        if (type == Type.MYSQL) {
            sb.append("ON DUPLICATE KEY UPDATE ");
            for (int i = 0; i < updates.length; i++) {
                if (i > 0) sb.append(",");
                sb.append(updates[i]).append("=VALUES(").append(updates[i]).append(")");
            }
        } else {
            sb.append("ON CONFLICT(").append(String.join(",", keys)).append(") DO UPDATE SET ");
            for (int i = 0; i < updates.length; i++) {
                if (i > 0) sb.append(",");
                sb.append(updates[i]).append("=excluded.").append(updates[i]);
            }
        }
        return sb.toString();
    }

    private void createTables() throws SQLException {
        String ai = type == Type.MYSQL ? "INT NOT NULL AUTO_INCREMENT PRIMARY KEY" : "INTEGER PRIMARY KEY AUTOINCREMENT";
        List<String> sql = new ArrayList<>();
        table(sql, "players", "uuid VARCHAR(36) NOT NULL PRIMARY KEY, name VARCHAR(16) NOT NULL, ip VARCHAR(64), "
                        + "first_join BIGINT NOT NULL, last_join BIGINT NOT NULL, playtime BIGINT NOT NULL DEFAULT 0, "
                        + "balance DECIMAL(24,8) NOT NULL DEFAULT 0",
                "name:name", "playtime:playtime", "balance:balance", "ip:ip");
        table(sql, "punishments", "id " + ai + ", type VARCHAR(16) NOT NULL, uuid VARCHAR(36), name VARCHAR(16), "
                        + "ip VARCHAR(64), reason VARCHAR(512), staff VARCHAR(32), staff_uuid VARCHAR(36), "
                        + "created BIGINT NOT NULL, expires BIGINT NOT NULL, active TINYINT NOT NULL DEFAULT 1, "
                        + "removed_by VARCHAR(32), removed_at BIGINT",
                "puuid:uuid,active", "pip:ip,active");
        table(sql, "homes", "uuid VARCHAR(36) NOT NULL, name VARCHAR(32) NOT NULL, world VARCHAR(64) NOT NULL, "
                + "x DOUBLE NOT NULL, y DOUBLE NOT NULL, z DOUBLE NOT NULL, yaw FLOAT NOT NULL, pitch FLOAT NOT NULL, "
                + "PRIMARY KEY (uuid, name)");
        table(sql, "job_listings", "uuid VARCHAR(36) NOT NULL PRIMARY KEY, name VARCHAR(16) NOT NULL, "
                + "work_type VARCHAR(64) NOT NULL, wage DECIMAL(20,2) NOT NULL, created BIGINT NOT NULL");
        table(sql, "job_offers", "id " + ai + ", employer_uuid VARCHAR(36) NOT NULL, employer_name VARCHAR(16) NOT NULL, "
                        + "worker_uuid VARCHAR(36) NOT NULL, worker_name VARCHAR(16) NOT NULL, description VARCHAR(256) NOT NULL, "
                        + "amount DECIMAL(20,2) NOT NULL, status VARCHAR(16) NOT NULL, created BIGINT NOT NULL, updated BIGINT NOT NULL",
                "employer:employer_uuid,status", "worker:worker_uuid,status");
        table(sql, "events", "id " + ai + ", name VARCHAR(64) NOT NULL, type VARCHAR(16) NOT NULL, "
                + "targets VARCHAR(1024) NOT NULL, start_time BIGINT NOT NULL, end_time BIGINT NOT NULL, "
                + "active TINYINT NOT NULL DEFAULT 1");
        table(sql, "event_scores", "event_id INT NOT NULL, uuid VARCHAR(36) NOT NULL, name VARCHAR(16) NOT NULL, "
                + "score BIGINT NOT NULL, PRIMARY KEY (event_id, uuid)");
        table(sql, "warps", "name VARCHAR(32) NOT NULL PRIMARY KEY, world VARCHAR(64) NOT NULL, "
                + "x DOUBLE NOT NULL, y DOUBLE NOT NULL, z DOUBLE NOT NULL, yaw FLOAT NOT NULL, pitch FLOAT NOT NULL");
        table(sql, "player_settings", "uuid VARCHAR(36) NOT NULL PRIMARY KEY, nick VARCHAR(512), nick_plain VARCHAR(32), "
                        + "pvp TINYINT NOT NULL DEFAULT 0, keep_inv TINYINT NOT NULL DEFAULT 1",
                "nickplain:nick_plain");

        try (Connection c = ds.getConnection(); Statement st = c.createStatement()) {
            for (String s : sql) st.execute(s);
        }
    }

    /** Adds CREATE TABLE (+ indexes) for the current dialect. Index spec: "name:col1,col2". */
    private void table(List<String> out, String name, String columns, String... indexes) {
        StringBuilder sb = new StringBuilder("CREATE TABLE IF NOT EXISTS ").append(t(name)).append(" (").append(columns);
        if (type == Type.MYSQL) {
            for (String idx : indexes) {
                String[] parts = idx.split(":");
                sb.append(", INDEX idx_").append(parts[0]).append(" (").append(parts[1]).append(")");
            }
            sb.append(") DEFAULT CHARSET=utf8mb4");
            out.add(sb.toString());
        } else {
            sb.append(")");
            out.add(sb.toString());
            for (String idx : indexes) {
                String[] parts = idx.split(":");
                out.add("CREATE INDEX IF NOT EXISTS " + t(name) + "_idx_" + parts[0] + " ON " + t(name) + " (" + parts[1] + ")");
            }
        }
    }

    // ------------------------------------------------------------------ execution helpers

    /** Runs on the database thread. */
    public <T> CompletableFuture<T> async(SqlFunction<T> fn) {
        CompletableFuture<T> future = new CompletableFuture<>();
        if (executor == null) {
            future.completeExceptionally(new IllegalStateException("Database not connected"));
            return future;
        }
        try {
            executor.execute(() -> {
                try (Connection c = ds.getConnection()) {
                    future.complete(fn.apply(c));
                } catch (Throwable t) {
                    plugin.getLogger().log(Level.SEVERE, "Database error: " + t.getMessage(), t);
                    future.completeExceptionally(t);
                }
            });
        } catch (RejectedExecutionException e) {
            future.completeExceptionally(e);
        }
        return future;
    }

    /** Runs on the database thread, then calls back on the main thread. */
    public <T> void async(SqlFunction<T> fn, Consumer<T> onResult) {
        async(fn, onResult, null);
    }

    public <T> void async(SqlFunction<T> fn, Consumer<T> onResult, Consumer<Throwable> onError) {
        async(fn).whenComplete((value, error) -> plugin.sync(() -> {
            if (error != null) {
                if (onError != null) onError.accept(error);
            } else if (onResult != null) {
                onResult.accept(value);
            }
        }));
    }

    /** Runs right now on the calling thread (use only off the main thread, or during shutdown). */
    public <T> T now(SqlFunction<T> fn) throws SQLException {
        try (Connection c = ds.getConnection()) {
            return fn.apply(c);
        }
    }

    /** Runs fn inside a transaction on the given connection. */
    public static <T> T transaction(Connection c, SqlFunction<T> fn) throws SQLException {
        boolean auto = c.getAutoCommit();
        c.setAutoCommit(false);
        try {
            T result = fn.apply(c);
            c.commit();
            return result;
        } catch (SQLException | RuntimeException e) {
            c.rollback();
            throw e;
        } finally {
            c.setAutoCommit(auto);
        }
    }

    public void shutdown() {
        if (executor != null) {
            executor.shutdown();
            try {
                if (!executor.awaitTermination(15, TimeUnit.SECONDS)) {
                    plugin.getLogger().warning("Database queue did not finish in time.");
                }
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }
        if (ds != null) ds.close();
    }
}
