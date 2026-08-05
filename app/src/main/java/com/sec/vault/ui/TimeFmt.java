package com.sec.vault.ui;

import java.util.Locale;
import java.util.concurrent.TimeUnit;

/** Short relative / clock labels for chat lists. */
public final class TimeFmt {
    private TimeFmt() {}

    public static String relative(long tsMs) {
        return list(tsMs);
    }

    /** Telegram-style list timestamp: HH:mm / Yesterday / weekday / d MMM. */
    public static String list(long tsMs) {
        if (tsMs <= 0) return "";
        java.util.Calendar then = java.util.Calendar.getInstance();
        then.setTimeInMillis(tsMs);
        java.util.Calendar now = java.util.Calendar.getInstance();
        if (sameDay(then, now)) {
            return clock(tsMs);
        }
        java.util.Calendar y = (java.util.Calendar) now.clone();
        y.add(java.util.Calendar.DAY_OF_YEAR, -1);
        if (sameDay(then, y)) return "Yesterday";
        long diff = Math.max(0, now.getTimeInMillis() - tsMs);
        if (diff < TimeUnit.DAYS.toMillis(7)) {
            return new java.text.SimpleDateFormat("EEE", Locale.ENGLISH)
                    .format(new java.util.Date(tsMs));
        }
        if (then.get(java.util.Calendar.YEAR) == now.get(java.util.Calendar.YEAR)) {
            return new java.text.SimpleDateFormat("d MMM", Locale.ENGLISH)
                    .format(new java.util.Date(tsMs));
        }
        return new java.text.SimpleDateFormat("d MMM yyyy", Locale.ENGLISH)
                .format(new java.util.Date(tsMs));
    }

    public static String clock(long tsMs) {
        if (tsMs <= 0) return "";
        return new java.text.SimpleDateFormat("HH:mm", Locale.ENGLISH)
                .format(new java.util.Date(tsMs));
    }

    public static String dayLabel(long tsMs) {
        if (tsMs <= 0) return "";
        java.util.Calendar then = java.util.Calendar.getInstance();
        then.setTimeInMillis(tsMs);
        java.util.Calendar now = java.util.Calendar.getInstance();
        if (sameDay(then, now)) return "Today";
        now.add(java.util.Calendar.DAY_OF_YEAR, -1);
        if (sameDay(then, now)) return "Yesterday";
        return new java.text.SimpleDateFormat("MMMM d", Locale.ENGLISH)
                .format(new java.util.Date(tsMs));
    }

    public static boolean sameDay(long a, long b) {
        java.util.Calendar ca = java.util.Calendar.getInstance();
        ca.setTimeInMillis(a);
        java.util.Calendar cb = java.util.Calendar.getInstance();
        cb.setTimeInMillis(b);
        return sameDay(ca, cb);
    }

    private static boolean sameDay(java.util.Calendar a, java.util.Calendar b) {
        return a.get(java.util.Calendar.YEAR) == b.get(java.util.Calendar.YEAR)
                && a.get(java.util.Calendar.DAY_OF_YEAR) == b.get(java.util.Calendar.DAY_OF_YEAR);
    }
}
