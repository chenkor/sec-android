package com.sec.vault.ui;

import java.util.Locale;
import java.util.concurrent.TimeUnit;

/** Short relative / clock labels for chat lists. */
public final class TimeFmt {
    private TimeFmt() {}

    public static String relative(long tsMs) {
        if (tsMs <= 0) return "";
        long now = System.currentTimeMillis();
        long diff = Math.max(0, now - tsMs);
        if (diff < TimeUnit.MINUTES.toMillis(1)) return "à l’instant";
        if (diff < TimeUnit.HOURS.toMillis(1)) {
            long m = TimeUnit.MILLISECONDS.toMinutes(diff);
            return "il y a " + m + " min";
        }
        if (diff < TimeUnit.DAYS.toMillis(1)) {
            long h = TimeUnit.MILLISECONDS.toHours(diff);
            return "il y a " + h + " h";
        }
        if (diff < TimeUnit.DAYS.toMillis(7)) {
            long d = TimeUnit.MILLISECONDS.toDays(diff);
            return "il y a " + d + " j";
        }
        java.text.SimpleDateFormat df = new java.text.SimpleDateFormat("d MMM", Locale.FRENCH);
        return df.format(new java.util.Date(tsMs));
    }

    public static String clock(long tsMs) {
        if (tsMs <= 0) return "";
        return new java.text.SimpleDateFormat("HH:mm", Locale.FRENCH)
                .format(new java.util.Date(tsMs));
    }

    public static String dayLabel(long tsMs) {
        if (tsMs <= 0) return "";
        java.util.Calendar then = java.util.Calendar.getInstance();
        then.setTimeInMillis(tsMs);
        java.util.Calendar now = java.util.Calendar.getInstance();
        if (sameDay(then, now)) return "Aujourd’hui";
        now.add(java.util.Calendar.DAY_OF_YEAR, -1);
        if (sameDay(then, now)) return "Hier";
        return new java.text.SimpleDateFormat("EEEE d MMMM", Locale.FRENCH)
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
