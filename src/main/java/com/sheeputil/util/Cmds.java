package com.sheeputil.util;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public final class Cmds {

    private Cmds() {
    }

    public static List<String> filter(List<String> options, String input) {
        String in = input.toLowerCase(Locale.ROOT);
        List<String> out = new ArrayList<>();
        for (String o : options) if (o.toLowerCase(Locale.ROOT).startsWith(in)) out.add(o);
        return out;
    }

    public static int parseInt(String s, int def) {
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException e) {
            return def;
        }
    }
}
