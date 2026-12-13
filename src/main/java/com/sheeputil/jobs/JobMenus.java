package com.sheeputil.jobs;

import com.sheeputil.SheepUtil;
import com.sheeputil.gui.ConfirmMenu;
import com.sheeputil.gui.Menu;
import com.sheeputil.util.Fmt;
import com.sheeputil.util.Items;
import com.sheeputil.util.Msg;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.inventory.ItemStack;

import java.util.List;

/** All GUIs for /job and /hire. */
public final class JobMenus {

    private JobMenus() {
    }

    private static SheepUtil plugin() {
        return SheepUtil.get();
    }

    private static Msg msg() {
        return SheepUtil.get().msg();
    }

    // ================================================================== /hire - browse workers

    public static class HireMenu extends Menu {
        private static final int PER_PAGE = 45;

        public HireMenu(Player p, int page) {
            JobManager jobs = plugin.jobs();
            List<JobManager.Listing> all = jobs.listings();
            int pages = Math.max(1, (all.size() + PER_PAGE - 1) / PER_PAGE);
            int pg = Math.max(0, Math.min(page, pages - 1));
            create(54, plugin.msg().get("gui.hire.title", "page", pg + 1, "pages", pages));
            fillRow(5);
            if (all.isEmpty()) {
                set(22, Items.button("gui.hire.empty", Material.BARRIER));
            }
            for (int i = 0; i < PER_PAGE && pg * PER_PAGE + i < all.size(); i++) {
                JobManager.Listing l = all.get(pg * PER_PAGE + i);
                boolean online = Bukkit.getPlayer(l.uuid()) != null;
                boolean self = l.uuid().equals(p.getUniqueId());
                ItemStack head = Items.headButton(l.uuid(), l.name(), self ? "gui.hire.worker-self" : "gui.hire.worker",
                        "player", l.name(), "type", l.workType(), "wage", Fmt.money(l.wage()),
                        "status", plugin.msg().raw(online ? "gui.hire.online" : "gui.hire.offline"),
                        "posted", Fmt.time(System.currentTimeMillis() - l.created()));
                set(i, head, e -> {
                    if (self) {
                        error(p);
                        plugin.msg().send(p, "jobs.cannot-hire-self");
                        return;
                    }
                    click(p);
                    startHire(p, l);
                });
            }
            if (pg > 0) set(45, Items.button("gui.common.previous", Material.ARROW), e -> switchTo(p, new HireMenu(p, pg - 1)));
            if (pg < pages - 1) set(53, Items.button("gui.common.next", Material.ARROW), e -> switchTo(p, new HireMenu(p, pg + 1)));
            set(48, Items.button("gui.hire.my-hires", Material.WRITABLE_BOOK), e -> {
                click(p);
                MyHiresMenu.show(p);
            });
            set(49, Items.button("gui.hire.help", Material.BOOK));
            set(50, Items.button("gui.hire.post-own", Material.PLAYER_HEAD), e -> {
                click(p);
                switchTo(p, new JobMenu(p));
            });
        }
    }

    /** Step 1: ask what the job is. Step 2: ask how much. Step 3: confirm. */
    static void startHire(Player p, JobManager.Listing l) {
        SheepUtil plugin = plugin();
        int maxLen = plugin.getConfig().getInt("jobs.max-description-length", 120);
        plugin.chatInput().prompt(p, msg().get("jobs.prompt-description", "player", l.name(), "type", l.workType()), desc -> {
            if (desc.length() < 3 || desc.length() > maxLen) {
                msg().send(p, "jobs.description-length", "max", maxLen);
                return;
            }
            plugin.chatInput().prompt(p, msg().get("jobs.prompt-amount", "player", l.name(), "wage", Fmt.money(l.wage())), text -> {
                double amount = text.equalsIgnoreCase("wage") || text.equalsIgnoreCase("ok") ? l.wage() : Fmt.parseAmount(text);
                double min = plugin.getConfig().getDouble("jobs.min-wage", 1);
                double max = plugin.getConfig().getDouble("jobs.max-wage", 1_000_000);
                if (amount <= 0) {
                    msg().send(p, "general.invalid-amount", "input", text);
                    return;
                }
                if (amount < min || amount > max) {
                    msg().send(p, "jobs.wage-range", "min", Fmt.money(min), "max", Fmt.money(max));
                    return;
                }
                confirmHire(p, l, desc, amount);
            }, null);
        }, null);
    }

    static void confirmHire(Player p, JobManager.Listing l, String desc, double amount) {
        SheepUtil plugin = plugin();
        ItemStack info = Items.headButton(l.uuid(), l.name(), "gui.hire-confirm.info", "player", l.name(),
                "type", l.workType(), "description", desc, "amount", Fmt.money(amount),
                "balance", Fmt.money(plugin.economy().cached(p)));
        new ConfirmMenu(msg().get("gui.hire-confirm.title", "player", l.name()), info,
                msg().get("gui.hire-confirm.pay.name", "amount", Fmt.money(amount)),
                msg().list("gui.hire-confirm.pay.lore", "amount", Fmt.money(amount), "player", l.name()),
                () -> {
                    if (plugin.jobs().listing(l.uuid()) == null) {
                        msg().send(p, "jobs.listing-gone", "player", l.name());
                        return;
                    }
                    plugin.jobs().createOffer(p, l, desc, amount, result -> {
                        switch (result) {
                            case OK -> msg().send(p, "jobs.offer-sent", "player", l.name(), "amount", Fmt.money(amount));
                            case INSUFFICIENT -> msg().send(p, "economy.insufficient", "amount", Fmt.money(amount));
                            case ERROR -> msg().send(p, "general.database-error");
                        }
                    });
                },
                () -> msg().send(p, "jobs.hire-cancelled")).open(p);
    }

    // ================================================================== /hire -> My hires (employer view)

    public static class MyHiresMenu extends Menu {

        static void show(Player p) {
            plugin().jobs().offersFor(p.getUniqueId(), false,
                    List.of(JobManager.Status.PENDING, JobManager.Status.ACCEPTED),
                    list -> {
                        if (p.isOnline()) new MyHiresMenu(p, list).open(p);
                    });
        }

        MyHiresMenu(Player p, List<JobManager.Offer> offers) {
            create(54, plugin.msg().get("gui.my-hires.title"));
            fillRow(5);
            if (offers.isEmpty()) set(22, Items.button("gui.my-hires.empty", Material.BARRIER));
            for (int i = 0; i < Math.min(45, offers.size()); i++) {
                JobManager.Offer o = offers.get(i);
                boolean pending = o.status() == JobManager.Status.PENDING;
                set(i, Items.headButton(o.worker(), o.workerName(), pending ? "gui.my-hires.pending" : "gui.my-hires.accepted",
                        "player", o.workerName(), "description", o.description(), "amount", Fmt.money(o.amount()),
                        "id", o.id(), "age", Fmt.time(System.currentTimeMillis() - o.created())), e -> {
                    click(p);
                    if (pending) {
                        switchTo(p, new ConfirmMenu(plugin.msg().get("gui.my-hires.cancel-title"),
                                Items.headButton(o.worker(), o.workerName(), "gui.my-hires.pending", "player", o.workerName(),
                                        "description", o.description(), "amount", Fmt.money(o.amount()), "id", o.id(),
                                        "age", Fmt.time(System.currentTimeMillis() - o.created())),
                                plugin.msg().get("gui.my-hires.cancel-yes.name"),
                                plugin.msg().list("gui.my-hires.cancel-yes.lore", "amount", Fmt.money(o.amount())),
                                () -> plugin.jobs().cancel(p, o.id(), r -> {
                                    if (r == null) plugin.msg().send(p, "jobs.action-failed");
                                    else plugin.msg().send(p, "jobs.cancelled", "player", o.workerName(), "amount", Fmt.money(o.amount()));
                                }), () -> show(p)));
                    } else {
                        switchTo(p, new ConfirmMenu(plugin.msg().get("gui.my-hires.complete-title"),
                                Items.headButton(o.worker(), o.workerName(), "gui.my-hires.accepted", "player", o.workerName(),
                                        "description", o.description(), "amount", Fmt.money(o.amount()), "id", o.id(),
                                        "age", Fmt.time(System.currentTimeMillis() - o.created())),
                                plugin.msg().get("gui.my-hires.complete-yes.name"),
                                plugin.msg().list("gui.my-hires.complete-yes.lore", "amount", Fmt.money(o.amount()), "player", o.workerName()),
                                () -> plugin.jobs().complete(p, o.id(), r -> {
                                    if (r == null) plugin.msg().send(p, "jobs.action-failed");
                                    else plugin.msg().send(p, "jobs.completed", "player", o.workerName(), "amount", Fmt.money(o.amount()));
                                }), () -> show(p)));
                    }
                });
            }
            set(45, Items.button("gui.common.back", Material.ARROW), e -> switchTo(p, new HireMenu(p, 0)));
            set(49, Items.button("gui.my-hires.help", Material.BOOK));
        }
    }

    // ================================================================== /job - worker home screen

    public static class JobMenu extends Menu {

        public JobMenu(Player p) {
            create(27, plugin.msg().get("gui.job.title"));
            fillEmpty();
            JobManager.Listing l = plugin.jobs().listing(p.getUniqueId());
            if (l == null) {
                set(11, Items.button("gui.job.create", Material.WRITABLE_BOOK), e -> {
                    click(p);
                    startPost(p);
                });
            } else {
                set(11, Items.headButton(p.getUniqueId(), p.getName(), "gui.job.current", "type", l.workType(),
                        "wage", Fmt.money(l.wage())), e -> {
                    click(p);
                    if (e.getClick() == ClickType.RIGHT || e.getClick() == ClickType.SHIFT_RIGHT) {
                        plugin.jobs().removeListing(p.getUniqueId());
                        plugin.msg().send(p, "jobs.removed");
                        switchTo(p, new JobMenu(p));
                    } else {
                        startPost(p);
                    }
                });
            }
            set(13, Items.button("gui.job.offers", Material.CHEST), e -> {
                click(p);
                OffersMenu.show(p);
            });
            set(15, Items.button("gui.job.active", Material.IRON_PICKAXE), e -> {
                click(p);
                ActiveJobsMenu.show(p);
            });
            set(22, Items.button("gui.job.help", Material.BOOK));
            set(26, Items.button("gui.job.browse", Material.SPYGLASS), e -> {
                click(p);
                switchTo(p, new HireMenu(p, 0));
            });
        }
    }

    static void startPost(Player p) {
        SheepUtil plugin = plugin();
        int maxLen = plugin.getConfig().getInt("jobs.max-work-type-length", 32);
        plugin.chatInput().prompt(p, msg().get("jobs.prompt-work-type"), type -> {
            if (type.length() < 2 || type.length() > maxLen) {
                msg().send(p, "jobs.work-type-length", "max", maxLen);
                return;
            }
            plugin.chatInput().prompt(p, msg().get("jobs.prompt-wage", "type", type), text -> {
                double wage = Fmt.parseAmount(text);
                double min = plugin.getConfig().getDouble("jobs.min-wage", 1);
                double max = plugin.getConfig().getDouble("jobs.max-wage", 1_000_000);
                if (wage <= 0) {
                    msg().send(p, "general.invalid-amount", "input", text);
                    return;
                }
                if (wage < min || wage > max) {
                    msg().send(p, "jobs.wage-range", "min", Fmt.money(min), "max", Fmt.money(max));
                    return;
                }
                plugin.jobs().post(p, type, wage);
                new JobMenu(p).open(p);
            }, null);
        }, null);
    }

    // ================================================================== /job -> offers for me

    public static class OffersMenu extends Menu {

        public static void show(Player p) {
            plugin().jobs().offersFor(p.getUniqueId(), true, List.of(JobManager.Status.PENDING), list -> {
                if (p.isOnline()) new OffersMenu(p, list).open(p);
            });
        }

        OffersMenu(Player p, List<JobManager.Offer> offers) {
            create(54, plugin.msg().get("gui.offers.title"));
            fillRow(5);
            if (offers.isEmpty()) set(22, Items.button("gui.offers.empty", Material.BARRIER));
            for (int i = 0; i < Math.min(45, offers.size()); i++) {
                JobManager.Offer o = offers.get(i);
                set(i, Items.headButton(o.employer(), o.employerName(), "gui.offers.offer", "player", o.employerName(),
                        "description", o.description(), "amount", Fmt.money(o.amount()), "id", o.id(),
                        "age", Fmt.time(System.currentTimeMillis() - o.created())), e -> {
                    click(p);
                    boolean right = e.getClick() == ClickType.RIGHT || e.getClick() == ClickType.SHIFT_RIGHT;
                    if (right) {
                        plugin.jobs().decline(p, o.id(), r -> {
                            if (r == null) plugin.msg().send(p, "jobs.action-failed");
                            else plugin.msg().send(p, "jobs.declined", "player", o.employerName());
                            show(p);
                        });
                    } else {
                        plugin.jobs().accept(p, o.id(), r -> {
                            if (r == null) plugin.msg().send(p, "jobs.action-failed");
                            else plugin.msg().send(p, "jobs.accepted", "player", o.employerName(), "amount", Fmt.money(o.amount()));
                            show(p);
                        });
                    }
                });
            }
            set(45, Items.button("gui.common.back", Material.ARROW), e -> switchTo(p, new JobMenu(p)));
            set(49, Items.button("gui.offers.help", Material.BOOK));
        }
    }

    // ================================================================== /job -> jobs I'm working on

    public static class ActiveJobsMenu extends Menu {

        public static void show(Player p) {
            plugin().jobs().offersFor(p.getUniqueId(), true, List.of(JobManager.Status.ACCEPTED), list -> {
                if (p.isOnline()) new ActiveJobsMenu(p, list).open(p);
            });
        }

        ActiveJobsMenu(Player p, List<JobManager.Offer> offers) {
            create(54, plugin.msg().get("gui.active.title"));
            fillRow(5);
            if (offers.isEmpty()) set(22, Items.button("gui.active.empty", Material.BARRIER));
            for (int i = 0; i < Math.min(45, offers.size()); i++) {
                JobManager.Offer o = offers.get(i);
                set(i, Items.headButton(o.employer(), o.employerName(), "gui.active.job", "player", o.employerName(),
                        "description", o.description(), "amount", Fmt.money(o.amount()), "id", o.id(),
                        "age", Fmt.time(System.currentTimeMillis() - o.created())), e -> {
                    if (e.getClick() != ClickType.SHIFT_RIGHT) return;
                    click(p);
                    switchTo(p, new ConfirmMenu(plugin.msg().get("gui.active.abandon-title"),
                            Items.button("gui.active.abandon-info", Material.PAPER, "player", o.employerName(),
                                    "amount", Fmt.money(o.amount())),
                            plugin.msg().get("gui.active.abandon-yes.name"),
                            plugin.msg().list("gui.active.abandon-yes.lore", "player", o.employerName()),
                            () -> plugin.jobs().abandon(p, o.id(), r -> {
                                if (r == null) plugin.msg().send(p, "jobs.action-failed");
                                else plugin.msg().send(p, "jobs.abandoned", "player", o.employerName());
                            }), () -> show(p)));
                });
            }
            set(45, Items.button("gui.common.back", Material.ARROW), e -> switchTo(p, new JobMenu(p)));
            set(49, Items.button("gui.active.help", Material.BOOK));
        }
    }
}
