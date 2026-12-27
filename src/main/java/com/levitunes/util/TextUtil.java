package com.levitunes.util;

public final class TextUtil {
    private TextUtil() { }

    /** Strips characters the in-game text renderer cannot draw (emoji, controls). */
    public static String clean(String s, int max) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(Math.min(s.length(), max));
        for (int i = 0; i < s.length() && sb.length() < max; i++) {
            char c = s.charAt(i);
            if (c < 0x20 || (c >= 0xD800 && c <= 0xDFFF)) continue;
            sb.append(c);
        }
        return sb.toString().trim();
    }

    public static String describe(Throwable t) {
        String name = t.getClass().getSimpleName();
        String msg = t.getMessage();
        String text = msg == null || msg.isEmpty() ? name : name + ": " + msg;
        return clean(text, 90);
    }

    /** Short text for the panel: the message first (the class name only when there is none). */
    public static String describeShort(Throwable t) {
        String msg = t.getMessage();
        Throwable c = t;
        while ((msg == null || msg.isEmpty()) && c.getCause() != null && c.getCause() != c) {
            c = c.getCause();
            msg = c.getMessage();
        }
        String text = msg == null || msg.isEmpty() ? c.getClass().getSimpleName() : msg;
        return clean(text, 120);
    }

    public static String formatTime(long ms) {
        if (ms < 0) ms = 0;
        long seconds = ms / 1000;
        return seconds / 60 + ":" + String.format("%02d", seconds % 60);
    }

    public static float clamp(float v, float lo, float hi) {
        return v < lo ? lo : Math.min(v, hi);
    }

    public static int clampInt(int v, int lo, int hi) {
        return v < lo ? lo : Math.min(v, hi);
    }

    public static String truncate(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max);
    }
}
