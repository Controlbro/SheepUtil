package com.sheeputil.blackjack;

import com.sheeputil.SheepUtil;
import com.sheeputil.gui.Menu;
import com.sheeputil.util.Cmds;
import com.sheeputil.util.Fmt;
import com.sheeputil.util.Items;
import com.sheeputil.util.Msg;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.NotNull;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Level;

/** /blackjack [bet] - bet menu + game table. */
public class BlackjackManager implements Listener, CommandExecutor, TabCompleter {

    private final SheepUtil plugin;
    private final Msg msg;
    private final Map<UUID, BlackjackGame> games = new HashMap<>();
    private final Map<UUID, Double> lastBet = new HashMap<>();

    public BlackjackManager(SheepUtil plugin) {
        this.plugin = plugin;
        this.msg = plugin.msg();
    }

    private double minBet() {
        return plugin.getConfig().getDouble("blackjack.min-bet", 10);
    }

    private double maxBet() {
        return plugin.getConfig().getDouble("blackjack.max-bet", 10000);
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender, @NotNull Command cmd, @NotNull String label, String @NotNull [] args) {
        if (!(sender instanceof Player p)) {
            msg.send(sender, "general.players-only");
            return true;
        }
        BlackjackGame running = games.get(p.getUniqueId());
        if (running != null && !running.finished) {
            new GameMenu(p, running).open(p);
            return true;
        }
        if (args.length > 0) {
            double bet = Fmt.parseAmount(args[0]);
            if (bet <= 0) {
                msg.send(p, "general.invalid-amount", "input", args[0]);
                return true;
            }
            start(p, bet);
        } else {
            new BetMenu(p, lastBet.getOrDefault(p.getUniqueId(), minBet())).open(p);
        }
        return true;
    }

    /** Takes the bet and deals. */
    void start(Player p, double bet) {
        bet = Fmt.round2(bet);
        if (bet < minBet() || bet > maxBet()) {
            msg.send(p, "blackjack.bet-range", "min", Fmt.money(minBet()), "max", Fmt.money(maxBet()));
            return;
        }
        BlackjackGame existing = games.get(p.getUniqueId());
        if (existing != null && (!existing.finished || existing.busy)) return;
        double b = bet;
        BlackjackGame placeholder = new BlackjackGame(p.getUniqueId(), b, 1);
        placeholder.busy = true;
        placeholder.finished = true;
        games.put(p.getUniqueId(), placeholder); // blocks double-starts while the bet is taken
        plugin.economy().withdraw(p.getUniqueId(), b, ok -> {
            games.remove(p.getUniqueId());
            if (!ok) {
                msg.send(p, "economy.insufficient", "amount", Fmt.money(b));
                return;
            }
            lastBet.put(p.getUniqueId(), b);
            BlackjackGame game = new BlackjackGame(p.getUniqueId(), b, plugin.getConfig().getInt("blackjack.decks", 6));
            games.put(p.getUniqueId(), game);
            if (BlackjackGame.natural(game.playerHand) || BlackjackGame.natural(game.dealerHand)) finish(p, game);
            if (p.isOnline()) new GameMenu(p, game).open(p);
        });
    }

    void hit(Player p, BlackjackGame g, GameMenu menu) {
        if (g.finished || g.busy) return;
        g.hit();
        p.playSound(p.getLocation(), Sound.ITEM_BOOK_PAGE_TURN, 1f, 1f);
        int total = BlackjackGame.total(g.playerHand);
        if (total > 21) finish(p, g);
        else if (total == 21) stand(p, g);
        menu.render();
    }

    void stand(Player p, BlackjackGame g) {
        if (g.finished || g.busy) return;
        g.dealerPlay(plugin.getConfig().getBoolean("blackjack.dealer-hits-soft-17", false));
        finish(p, g);
    }

    void doubleDown(Player p, BlackjackGame g, GameMenu menu) {
        if (!g.canDouble()) return;
        g.busy = true;
        double extra = g.bet;
        plugin.economy().withdraw(p.getUniqueId(), extra, ok -> {
            g.busy = false;
            if (!ok) {
                msg.send(p, "blackjack.cant-double", "amount", Fmt.money(extra));
                if (g.finished) menu.render();
                return;
            }
            if (g.finished) { // closed while we were taking the money: give the extra back
                plugin.economy().deposit(p.getUniqueId(), extra, x -> {
                });
                return;
            }
            g.bet += extra;
            g.doubled = true;
            g.hit();
            if (BlackjackGame.total(g.playerHand) <= 21) {
                g.dealerPlay(plugin.getConfig().getBoolean("blackjack.dealer-hits-soft-17", false));
            }
            finish(p, g);
            menu.render();
        });
    }

    private void finish(Player p, BlackjackGame g) {
        if (g.result != null) return;
        g.settle(plugin.getConfig().getDouble("blackjack.blackjack-payout", 1.5));
        if (g.payout > 0) {
            plugin.economy().deposit(g.player, g.payout, ok -> {
                if (!ok) plugin.getLogger().warning("Blackjack payout of " + g.payout + " to " + g.player + " failed!");
            });
        }
        String key = "blackjack.result-" + g.result.name().toLowerCase();
        Object[] kv = {"bet", Fmt.money(g.bet), "payout", Fmt.money(g.payout), "profit", Fmt.money(g.payout - g.bet),
                "player_total", BlackjackGame.total(g.playerHand), "dealer_total", BlackjackGame.total(g.dealerHand)};
        if (p.isOnline()) {
            msg.send(p, key, kv);
            boolean won = g.result == BlackjackGame.Result.WIN || g.result == BlackjackGame.Result.BLACKJACK;
            p.playSound(p.getLocation(), won ? Sound.ENTITY_PLAYER_LEVELUP : Sound.BLOCK_NOTE_BLOCK_BASS, 0.8f, won ? 1.2f : 0.7f);
        }
    }

    /** Closing the table mid-hand stands automatically (so closing can't be used to dodge a loss). */
    void autoStand(Player p, BlackjackGame g) {
        if (g.finished || g.busy) return;
        if (p.isOnline()) msg.send(p, "blackjack.auto-stand");
        stand(p, g);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        BlackjackGame g = games.remove(e.getPlayer().getUniqueId());
        if (g != null) autoStand(e.getPlayer(), g);
        lastBet.remove(e.getPlayer().getUniqueId());
    }

    /** On shutdown unfinished hands are refunded. */
    public void shutdown() {
        for (BlackjackGame g : games.values()) {
            if (g.finished || g.result != null) continue;
            g.finished = true;
            try {
                plugin.db().now(c -> plugin.economy().depositSql(c, g.player, g.bet));
            } catch (Exception e) {
                plugin.getLogger().log(Level.WARNING, "Could not refund blackjack bet for " + g.player, e);
            }
        }
        games.clear();
    }

    @Override
    public List<String> onTabComplete(@NotNull CommandSender sender, @NotNull Command cmd, @NotNull String label, String @NotNull [] args) {
        if (args.length == 1) return Cmds.filter(List.of(String.valueOf((int) minBet()), "100", "1000", String.valueOf((int) maxBet())), args[0]);
        return List.of();
    }

    // ================================================================== menus

    private static ItemStack card(BlackjackGame.Card c) {
        Msg m = Msg.get();
        ItemStack it = Items.item(c.red() ? Material.RED_STAINED_GLASS_PANE : Material.WHITE_STAINED_GLASS_PANE,
                m.get(c.red() ? "gui.blackjack.card-red" : "gui.blackjack.card-black", "card", c.label()),
                m.list("gui.blackjack.card-lore", "value", c.rank() == 1 ? "1 / 11" : String.valueOf(c.value())));
        it.setAmount(c.rank() == 1 ? 1 : Math.min(10, c.rank()));
        return it;
    }

    class BetMenu extends Menu {
        private final Player player;
        private double bet;

        BetMenu(Player p, double initial) {
            this.player = p;
            this.bet = Math.max(minBet(), Math.min(maxBet(), initial));
            create(45, plugin.msg().get("gui.blackjack.bet-title"));
            render();
        }

        private void render() {
            clear();
            fillEmpty();
            List<Integer> chips = plugin.getConfig().getIntegerList("blackjack.chips");
            if (chips.isEmpty()) chips = List.of(10, 50, 100, 500, 1000, 5000);
            Material[] mats = {Material.WHITE_CONCRETE, Material.RED_CONCRETE, Material.LIME_CONCRETE, Material.BLUE_CONCRETE,
                    Material.BLACK_CONCRETE, Material.PURPLE_CONCRETE, Material.ORANGE_CONCRETE};
            int[] slots = {10, 11, 12, 13, 14, 15, 16};
            for (int i = 0; i < Math.min(chips.size(), slots.length); i++) {
                int chip = chips.get(i);
                set(slots[i], Items.button("gui.blackjack.chip", mats[i % mats.length], "amount", Fmt.money(chip)), e -> {
                    click(player);
                    boolean remove = e.getClick() == ClickType.RIGHT || e.getClick() == ClickType.SHIFT_RIGHT;
                    bet = Math.max(minBet(), Math.min(maxBet(), bet + (remove ? -chip : chip)));
                    render();
                });
            }
            set(22, Items.button("gui.blackjack.current-bet", Material.GOLD_BLOCK, "bet", Fmt.money(bet),
                    "min", Fmt.money(minBet()), "max", Fmt.money(maxBet()), "balance", Fmt.money(plugin.economy().cached(player))));
            set(29, Items.button("gui.blackjack.min", Material.IRON_NUGGET, "amount", Fmt.money(minBet())), e -> {
                click(player);
                bet = minBet();
                render();
            });
            set(33, Items.button("gui.blackjack.max", Material.NETHER_STAR, "amount", Fmt.money(maxBet())), e -> {
                click(player);
                bet = Math.min(maxBet(), Math.max(minBet(), Math.floor(plugin.economy().cached(player))));
                render();
            });
            set(31, Items.button("gui.blackjack.deal", Material.LIME_STAINED_GLASS, "bet", Fmt.money(bet)), e -> {
                click(player);
                closeLater(player);
                double b = bet;
                plugin.later(2, () -> start(player, b));
            });
            set(40, Items.button("gui.blackjack.rules", Material.BOOK, "min", Fmt.money(minBet()), "max", Fmt.money(maxBet())));
        }
    }

    class GameMenu extends Menu {
        private final Player player;
        private final BlackjackGame game;

        GameMenu(Player p, BlackjackGame g) {
            this.player = p;
            this.game = g;
            create(54, plugin.msg().get("gui.blackjack.game-title"));
            render();
        }

        void render() {
            clear();
            for (int i = 0; i < 54; i++) inventory.setItem(i, Items.filler(Material.GREEN_STAINED_GLASS_PANE));
            boolean reveal = game.finished;
            // dealer row
            set(0, Items.button("gui.blackjack.dealer", Material.SKELETON_SKULL,
                    "total", reveal ? String.valueOf(BlackjackGame.total(game.dealerHand)) : "?"));
            for (int i = 0; i < Math.min(8, game.dealerHand.size()); i++) {
                if (i == 1 && !reveal) set(1 + i, Items.button("gui.blackjack.hidden", Material.BLACK_STAINED_GLASS_PANE));
                else set(1 + i, card(game.dealerHand.get(i)));
            }
            // player row
            set(18, Items.headButton(player.getUniqueId(), player.getName(), "gui.blackjack.you",
                    "total", BlackjackGame.total(game.playerHand), "bet", Fmt.money(game.bet)));
            for (int i = 0; i < Math.min(8, game.playerHand.size()); i++) set(19 + i, card(game.playerHand.get(i)));

            if (!game.finished) {
                set(46, Items.button("gui.blackjack.hit", Material.LIME_CONCRETE), e -> hit(player, game, this));
                set(48, Items.button("gui.blackjack.stand", Material.RED_CONCRETE), e -> {
                    click(player);
                    stand(player, game);
                    render();
                });
                if (game.canDouble()) {
                    set(50, Items.button("gui.blackjack.double", Material.GOLD_INGOT, "amount", Fmt.money(game.bet)), e -> {
                        click(player);
                        doubleDown(player, game, this);
                    });
                }
                set(52, Items.button("gui.blackjack.bet-info", Material.SUNFLOWER, "bet", Fmt.money(game.bet)));
            } else if (game.result != null) {
                String key = "gui.blackjack.result-" + game.result.name().toLowerCase();
                Material mat = switch (game.result) {
                    case BLACKJACK, WIN -> Material.EMERALD_BLOCK;
                    case PUSH -> Material.IRON_BLOCK;
                    default -> Material.REDSTONE_BLOCK;
                };
                set(40, Items.button(key, mat, "payout", Fmt.money(game.payout), "bet", Fmt.money(game.bet),
                        "profit", Fmt.money(game.payout - game.bet)));
                double again = lastBet.getOrDefault(player.getUniqueId(), game.bet);
                set(47, Items.button("gui.blackjack.again", Material.LIME_CONCRETE, "bet", Fmt.money(again)), e -> {
                    click(player);
                    closeLater(player);
                    plugin.later(2, () -> start(player, again));
                });
                set(49, Items.button("gui.blackjack.change-bet", Material.GOLD_NUGGET), e -> {
                    click(player);
                    switchTo(player, new BetMenu(player, again));
                });
                set(51, Items.button("gui.blackjack.leave", Material.OAK_DOOR), e -> closeLater(player));
            }
        }

        @Override
        public void onClose(InventoryCloseEvent e) {
            if (!game.finished && !game.busy) {
                autoStand(player, game);
            }
            if (game.finished && !game.busy) {
                BlackjackGame current = games.get(player.getUniqueId());
                if (current == game) games.remove(player.getUniqueId());
            }
        }
    }

}
