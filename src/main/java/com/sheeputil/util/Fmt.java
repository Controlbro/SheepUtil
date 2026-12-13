package com.sheeputil.util;

import org.bukkit.configuration.file.FileConfiguration;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Number, money, time and duration formatting / parsing. */
public final class Fmt {

    private static final Pattern DURATION = Pattern.compile("(\\d+)(mo|y|w|d|h|m|s)", Pattern.CASE_INSENSITIVE);
    private static DecimalFormat money = new DecimalFormat("$#,##0.00", DecimalFormatSymbols.getInstance(Locale.US));
    private static final DecimalFormat NUMBER = new DecimalFormat("#,##0", DecimalFormatSymbols.getInstance(Locale.US));

    private Fmt() {
    }

    public static void init(FileConfiguration cfg) {
        try {
            money = new DecimalFormat(cfg.getString("economy.currency-format", "$#,##0.00"),
                    DecimalFormatSymbols.getInstance(Locale.US));
        } catch (IllegalArgumentException e) {
            money = new DecimalFormat("$#,##0.00", DecimalFormatSymbols.getInstance(Locale.US));
        }
    }

    public static synchronized String money(double amount) {
        return money.format(amount);
    }

    public static synchronized String number(long n) {
        return NUMBER.format(n);
    }

    public static double round2(double v) {
        if (Double.isNaN(v) || Double.isInfinite(v)) return 0;
        return BigDecimal.valueOf(v).setScale(2, RoundingMode.HALF_UP).doubleValue();
    }

    /** Parses "1500", "1,500", "$1.5k", "2m". Returns -1 if invalid. */
    public static double parseAmount(String s) {
        if (s == null) return -1;
        s = s.trim().toLowerCase(Locale.ROOT).replace(",", "").replace("$", "");
        if (s.isEmpty()) return -1;
        double mult = 1;
        char last = s.charAt(s.length() - 1);
        if (last == 'k') mult = 1_000;
        else if (last == 'm') mult = 1_000_000;
        else if (last == 'b') mult = 1_000_000_000;
        if (mult != 1) s = s.substring(0, s.length() - 1);
        try {
            double v = Double.parseDouble(s) * mult;
            if (Double.isNaN(v) || Double.isInfinite(v) || v <= 0) return -1;
            return round2(v);
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /** Parses "1d12h", "30m", "2w", "1mo", "1y". Returns -1 if invalid. */
    public static long parseDuration(String s) {
        if (s == null || s.isEmpty()) return -1;
        Matcher m = DURATION.matcher(s);
        long total = 0;
        int consumed = 0;
        while (m.find()) {
            if (m.start() != consumed) return -1;
            consumed = m.end();
            long n;
            try {
                n = Long.parseLong(m.group(1));
            } catch (NumberFormatException e) {
                return -1;
            }
            total += switch (m.group(2).toLowerCase(Locale.ROOT)) {
                case "s" -> n * 1000L;
                case "m" -> n * 60_000L;
                case "h" -> n * 3_600_000L;
                case "d" -> n * 86_400_000L;
                case "w" -> n * 604_800_000L;
                case "mo" -> n * 2_592_000_000L;
                case "y" -> n * 31_536_000_000L;
                default -> 0L;
            };
        }
        if (consumed != s.length() || total <= 0) return -1;
        return total;
    }

    /** 93784000 -> "1d 2h 3m". */
    public static String time(long ms) {
        if (ms < 0) ms = 0;
        long secs = ms / 1000;
        long d = secs / 86400;
        long h = (secs % 86400) / 3600;
        long m = (secs % 3600) / 60;
        long s = secs % 60;
        StringBuilder sb = new StringBuilder();
        if (d > 0) sb.append(d).append("d ");
        if (h > 0) sb.append(h).append("h ");
        if (m > 0 && d == 0) sb.append(m).append("m ");
        if (d == 0 && h == 0) sb.append(s).append("s ");
        return sb.toString().trim();
    }

    /** Short clock format used for countdowns, e.g. 1:05:09 or 4:59. */
    public static String clock(long ms) {
        if (ms < 0) ms = 0;
        long secs = ms / 1000;
        long h = secs / 3600;
        long m = (secs % 3600) / 60;
        long s = secs % 60;
        if (h > 0) return String.format("%d:%02d:%02d", h, m, s);
        return String.format("%d:%02d", m, s);
    }

    public static String date(long epochMs) {
        return new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(new Date(epochMs));
    }
}
