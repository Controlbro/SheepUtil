package com.sheeputil.jobs;

import com.sheeputil.SheepUtil;
import com.sheeputil.db.Database;
import com.sheeputil.util.Fmt;
import com.sheeputil.util.Msg;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * Job board. Workers post "looking for work" listings with /job; employers make offers with /hire.
 * The employer's money is taken immediately and held in escrow; it is paid to the worker when the employer marks
 * the job done, or refunded if the offer is declined, cancelled, expires or the worker abandons the job.
 * Every status change is a guarded UPDATE so money can only move once.
 */
public class JobManager implements Listener {

    public record Listing(UUID uuid, String name, String workType, double wage, long created) {
    }

    public enum Status { PENDING, ACCEPTED, DECLINED, CANCELLED, COMPLETED, ABANDONED, EXPIRED, REFUNDED }

    public record Offer(int id, UUID employer, String employerName, UUID worker, String workerName, String description,
                        double amount, Status status, long created, long updated) {
    }

    private final SheepUtil plugin;
    private final Database db;
    private final Msg msg;
    private final Map<UUID, Listing> listings = new ConcurrentHashMap<>();

    public JobManager(SheepUtil plugin) {
        this.plugin = plugin;
        this.db = plugin.db();
        this.msg = plugin.msg();
    }

    // ------------------------------------------------------------------ listings

    public void load() {
        db.async(c -> {
            List<Listing> out = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement("SELECT * FROM " + db.t("job_listings"));
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new Listing(UUID.fromString(rs.getString("uuid")), rs.getString("name"),
                            rs.getString("work_type"), rs.getDouble("wage"), rs.getLong("created")));
                }
            }
            return out;
        }, list -> list.forEach(l -> listings.put(l.uuid(), l)));
    }

    public List<Listing> listings() {
        List<Listing> list = new ArrayList<>(listings.values());
        list.sort(Comparator.comparingLong(Listing::created).reversed());
        return list;
    }

    public Listing listing(UUID uuid) {
        return listings.get(uuid);
    }

    public void post(Player p, String workType, double wage) {
        Listing l = new Listing(p.getUniqueId(), p.getName(), workType, Fmt.round2(wage), System.currentTimeMillis());
        boolean isNew = !listings.containsKey(p.getUniqueId());
        listings.put(l.uuid(), l);
        db.async(c -> {
            try (PreparedStatement ps = c.prepareStatement(db.upsert("job_listings",
                    new String[]{"uuid", "name", "work_type", "wage", "created"}, new String[]{"uuid"},
                    new String[]{"name", "work_type", "wage", "created"}))) {
                ps.setString(1, l.uuid().toString());
                ps.setString(2, l.name());
                ps.setString(3, l.workType());
                ps.setDouble(4, l.wage());
                ps.setLong(5, l.created());
                return ps.executeUpdate();
            }
        });
        msg.send(p, isNew ? "jobs.posted" : "jobs.updated", "type", workType, "wage", Fmt.money(l.wage()));
        if (plugin.getConfig().getBoolean("jobs.announce-new-listings", true)) {
            for (Player other : Bukkit.getOnlinePlayers()) {
                if (!other.equals(p)) msg.send(other, "jobs.announce", "player", p.getName(), "type", workType,
                        "wage", Fmt.money(l.wage()));
            }
        }
    }

    public boolean removeListing(UUID uuid) {
        if (listings.remove(uuid) == null) return false;
        db.async(c -> {
            try (PreparedStatement ps = c.prepareStatement("DELETE FROM " + db.t("job_listings") + " WHERE uuid=?")) {
                ps.setString(1, uuid.toString());
                return ps.executeUpdate();
            }
        });
        return true;
    }

    // ------------------------------------------------------------------ offers

    private Offer read(ResultSet rs) throws SQLException {
        Status st;
        try {
            st = Status.valueOf(rs.getString("status"));
        } catch (IllegalArgumentException e) {
            st = Status.PENDING;
        }
        return new Offer(rs.getInt("id"), UUID.fromString(rs.getString("employer_uuid")), rs.getString("employer_name"),
                UUID.fromString(rs.getString("worker_uuid")), rs.getString("worker_name"), rs.getString("description"),
                rs.getDouble("amount"), st, rs.getLong("created"), rs.getLong("updated"));
    }

    private Offer find(Connection c, int id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT * FROM " + db.t("job_offers") + " WHERE id=?")) {
            ps.setInt(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? read(rs) : null;
            }
        }
    }

    public void offersFor(UUID uuid, boolean asWorker, List<Status> statuses, Consumer<List<Offer>> callback) {
        StringBuilder in = new StringBuilder();
        for (Status s : statuses) in.append(in.isEmpty() ? "'" : ",'").append(s.name()).append("'");
        String col = asWorker ? "worker_uuid" : "employer_uuid";
        db.async(c -> {
            List<Offer> out = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement("SELECT * FROM " + db.t("job_offers") + " WHERE " + col
                    + "=? AND status IN (" + in + ") ORDER BY id DESC LIMIT 45")) {
                ps.setString(1, uuid.toString());
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) out.add(read(rs));
                }
            }
            return out;
        }, callback, e -> callback.accept(List.of()));
    }

    public enum CreateResult { OK, INSUFFICIENT, ERROR }

    /** Takes the money from the employer and creates a PENDING offer, in one transaction. */
    public void createOffer(Player employer, Listing listing, String description, double amount, Consumer<CreateResult> callback) {
        double amt = Fmt.round2(amount);
        UUID eid = employer.getUniqueId();
        String ename = employer.getName();
        db.async(c -> Database.transaction(c, conn -> {
            if (!plugin.economy().withdrawSql(conn, eid, amt)) return null;
            long now = System.currentTimeMillis();
            try (PreparedStatement ps = conn.prepareStatement("INSERT INTO " + db.t("job_offers")
                    + " (employer_uuid, employer_name, worker_uuid, worker_name, description, amount, status, created, updated)"
                    + " VALUES (?,?,?,?,?,?,?,?,?)", Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, eid.toString());
                ps.setString(2, ename);
                ps.setString(3, listing.uuid().toString());
                ps.setString(4, listing.name());
                ps.setString(5, description);
                ps.setDouble(6, amt);
                ps.setString(7, Status.PENDING.name());
                ps.setLong(8, now);
                ps.setLong(9, now);
                ps.executeUpdate();
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    keys.next();
                    return new Offer(keys.getInt(1), eid, ename, listing.uuid(), listing.name(), description, amt,
                            Status.PENDING, now, now);
                }
            }
        }), offer -> {
            if (offer == null) {
                callback.accept(CreateResult.INSUFFICIENT);
                return;
            }
            callback.accept(CreateResult.OK);
            Player worker = Bukkit.getPlayer(offer.worker());
            if (worker != null) {
                msg.send(worker, "jobs.offer-received", "player", ename, "amount", Fmt.money(amt), "description", description);
                success(worker);
            }
        }, e -> {
            plugin.economy().refresh(eid);
            callback.accept(CreateResult.ERROR);
        });
    }

    /**
     * Moves an offer from one status to another. actor must be the worker/employer (null = admin).
     * payTo: who receives the escrowed money (null = nobody, money stays in escrow).
     */
    private void transition(int id, Status from, Status to, UUID actor, boolean actorIsWorker, boolean payWorker,
                            boolean refundEmployer, Consumer<Offer> callback) {
        db.async(c -> Database.transaction(c, conn -> {
            Offer o = find(conn, id);
            if (o == null || o.status() != from) return null;
            if (actor != null && !(actorIsWorker ? o.worker() : o.employer()).equals(actor)) return null;
            try (PreparedStatement ps = conn.prepareStatement("UPDATE " + db.t("job_offers")
                    + " SET status=?, updated=? WHERE id=? AND status=?")) {
                ps.setString(1, to.name());
                ps.setLong(2, System.currentTimeMillis());
                ps.setInt(3, id);
                ps.setString(4, from.name());
                if (ps.executeUpdate() != 1) return null;
            }
            if (payWorker && !plugin.economy().depositSql(conn, o.worker(), o.amount())) throw new SQLException("Worker account missing");
            if (refundEmployer && !plugin.economy().depositSql(conn, o.employer(), o.amount())) throw new SQLException("Employer account missing");
            return new Offer(o.id(), o.employer(), o.employerName(), o.worker(), o.workerName(), o.description(),
                    o.amount(), to, o.created(), System.currentTimeMillis());
        }), callback, e -> callback.accept(null));
    }

    public void accept(Player worker, int id, Consumer<Offer> cb) {
        transition(id, Status.PENDING, Status.ACCEPTED, worker.getUniqueId(), true, false, false, o -> {
            if (o != null) {
                notify(o.employer(), "jobs.notify-accepted", o);
                if (plugin.getConfig().getBoolean("jobs.remove-listing-when-hired", false)) removeListing(o.worker());
            }
            cb.accept(o);
        });
    }

    public void decline(Player worker, int id, Consumer<Offer> cb) {
        transition(id, Status.PENDING, Status.DECLINED, worker.getUniqueId(), true, false, true, o -> {
            if (o != null) notify(o.employer(), "jobs.notify-declined", o);
            cb.accept(o);
        });
    }

    public void cancel(Player employer, int id, Consumer<Offer> cb) {
        transition(id, Status.PENDING, Status.CANCELLED, employer.getUniqueId(), false, false, true, o -> {
            if (o != null) notify(o.worker(), "jobs.notify-cancelled", o);
            cb.accept(o);
        });
    }

    public void complete(Player employer, int id, Consumer<Offer> cb) {
        transition(id, Status.ACCEPTED, Status.COMPLETED, employer.getUniqueId(), false, true, false, o -> {
            if (o != null) notify(o.worker(), "jobs.notify-paid", o);
            cb.accept(o);
        });
    }

    public void abandon(Player worker, int id, Consumer<Offer> cb) {
        transition(id, Status.ACCEPTED, Status.ABANDONED, worker.getUniqueId(), true, false, true, o -> {
            if (o != null) notify(o.employer(), "jobs.notify-abandoned", o);
            cb.accept(o);
        });
    }

    /** Admin: pay the worker for a PENDING or ACCEPTED offer. */
    public void adminRelease(int id, Consumer<Offer> cb) {
        transition(id, Status.ACCEPTED, Status.COMPLETED, null, false, true, false, o -> {
            if (o != null) {
                notify(o.worker(), "jobs.notify-paid", o);
                cb.accept(o);
            } else {
                transition(id, Status.PENDING, Status.COMPLETED, null, false, true, false, o2 -> {
                    if (o2 != null) notify(o2.worker(), "jobs.notify-paid", o2);
                    cb.accept(o2);
                });
            }
        });
    }

    /** Admin: refund the employer for a PENDING or ACCEPTED offer. */
    public void adminRefund(int id, Consumer<Offer> cb) {
        transition(id, Status.ACCEPTED, Status.REFUNDED, null, false, false, true, o -> {
            if (o != null) {
                notify(o.employer(), "jobs.notify-refunded", o);
                cb.accept(o);
            } else {
                transition(id, Status.PENDING, Status.REFUNDED, null, false, false, true, o2 -> {
                    if (o2 != null) notify(o2.employer(), "jobs.notify-refunded", o2);
                    cb.accept(o2);
                });
            }
        });
    }

    public void expireOldOffers() {
        long cutoff = System.currentTimeMillis() - plugin.getConfig().getLong("jobs.offer-expire-hours", 72) * 3_600_000L;
        db.async(c -> {
            List<Integer> ids = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement("SELECT id FROM " + db.t("job_offers")
                    + " WHERE status='PENDING' AND created<?")) {
                ps.setLong(1, cutoff);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) ids.add(rs.getInt(1));
                }
            }
            return ids;
        }, ids -> {
            for (int id : ids) {
                transition(id, Status.PENDING, Status.EXPIRED, null, false, false, true, o -> {
                    if (o != null) notify(o.employer(), "jobs.notify-expired", o);
                });
            }
        });
    }

    private void notify(UUID who, String path, Offer o) {
        Player p = Bukkit.getPlayer(who);
        if (p == null) return;
        msg.send(p, path, "id", o.id(), "employer", o.employerName(), "worker", o.workerName(),
                "amount", Fmt.money(o.amount()), "description", o.description());
        success(p);
    }

    private static void success(Player p) {
        p.playSound(p.getLocation(), org.bukkit.Sound.BLOCK_NOTE_BLOCK_PLING, 0.8f, 1.4f);
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        UUID id = p.getUniqueId();
        plugin.later(60, () -> {
            if (!p.isOnline()) return;
            offersFor(id, true, List.of(Status.PENDING), list -> {
                if (!list.isEmpty()) msg.send(p, "jobs.join-pending-offers", "count", list.size());
            });
            offersFor(id, false, List.of(Status.ACCEPTED), list -> {
                if (!list.isEmpty()) msg.send(p, "jobs.join-active-hires", "count", list.size());
            });
        });
    }
}
