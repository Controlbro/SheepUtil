package com.sheeputil.blackjack;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

/** Pure game logic for one hand of blackjack. */
public class BlackjackGame {

    public record Card(int rank, int suit) {
        static final String[] RANKS = {"", "A", "2", "3", "4", "5", "6", "7", "8", "9", "10", "J", "Q", "K"};
        static final String[] SUITS = {"♠", "♥", "♦", "♣"};

        public int value() {
            return rank == 1 ? 11 : Math.min(10, rank);
        }

        public boolean red() {
            return suit == 1 || suit == 2;
        }

        public String label() {
            return RANKS[rank] + SUITS[suit];
        }
    }

    public enum Result { BLACKJACK, WIN, PUSH, LOSE, BUST }

    public final UUID player;
    public double bet;
    public final List<Card> playerHand = new ArrayList<>();
    public final List<Card> dealerHand = new ArrayList<>();
    private final List<Card> shoe = new ArrayList<>();
    public boolean doubled;
    public boolean finished;
    public boolean busy;
    public Result result;
    public double payout;

    public BlackjackGame(UUID player, double bet, int decks) {
        this.player = player;
        this.bet = bet;
        for (int d = 0; d < Math.max(1, decks); d++) {
            for (int s = 0; s < 4; s++) for (int r = 1; r <= 13; r++) shoe.add(new Card(r, s));
        }
        Collections.shuffle(shoe, new java.security.SecureRandom());
        playerHand.add(draw());
        dealerHand.add(draw());
        playerHand.add(draw());
        dealerHand.add(draw());
    }

    public Card draw() {
        return shoe.removeLast();
    }

    public static int total(List<Card> hand) {
        int total = 0;
        int aces = 0;
        for (Card c : hand) {
            total += c.value();
            if (c.rank() == 1) aces++;
        }
        while (total > 21 && aces > 0) {
            total -= 10;
            aces--;
        }
        return total;
    }

    /** True if the hand counts an ace as 11. */
    public static boolean soft(List<Card> hand) {
        int hard = 0;
        boolean ace = false;
        for (Card c : hand) {
            hard += c.rank() == 1 ? 1 : Math.min(10, c.rank());
            if (c.rank() == 1) ace = true;
        }
        return ace && hard + 10 <= 21;
    }

    public static boolean natural(List<Card> hand) {
        return hand.size() == 2 && total(hand) == 21;
    }

    public boolean canDouble() {
        return !finished && !busy && !doubled && playerHand.size() == 2;
    }

    public void hit() {
        playerHand.add(draw());
    }

    public void dealerPlay(boolean hitSoft17) {
        while (true) {
            int t = total(dealerHand);
            if (t < 17 || (hitSoft17 && t == 17 && soft(dealerHand))) dealerHand.add(draw());
            else break;
        }
    }

    /** Works out the result and how much is paid back (including the original bet). */
    public void settle(double blackjackPayout) {
        finished = true;
        int p = total(playerHand);
        int d = total(dealerHand);
        boolean pBJ = natural(playerHand) && !doubled;
        boolean dBJ = natural(dealerHand);
        if (p > 21) {
            result = Result.BUST;
            payout = 0;
        } else if (pBJ && !dBJ) {
            result = Result.BLACKJACK;
            payout = bet + bet * blackjackPayout;
        } else if (dBJ && !pBJ) {
            result = Result.LOSE;
            payout = 0;
        } else if (pBJ) {
            result = Result.PUSH;
            payout = bet;
        } else if (d > 21 || p > d) {
            result = Result.WIN;
            payout = bet * 2;
        } else if (p == d) {
            result = Result.PUSH;
            payout = bet;
        } else {
            result = Result.LOSE;
            payout = 0;
        }
    }
}
