package com.sec.vault.crypto;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PersistableBundle;

/**
 * Copies sensitive text marked as such (API 33+) and clears the clipboard after a short TTL.
 */
public final class SecureClipboard {
    private static final long CLEAR_AFTER_MS = 45_000L;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static Runnable pendingClear;

    private SecureClipboard() {}

    public static void copy(Context context, String label, String text) {
        if (context == null || text == null) return;
        ClipboardManager cm = (ClipboardManager) context.getApplicationContext()
                .getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm == null) return;

        ClipData clip = ClipData.newPlainText(label == null ? "sec" : label, text);
        if (Build.VERSION.SDK_INT >= 24) {
            PersistableBundle extras = new PersistableBundle();
            extras.putBoolean("android.content.extra.IS_SENSITIVE", true);
            clip.getDescription().setExtras(extras);
        }
        cm.setPrimaryClip(clip);

        if (pendingClear != null) MAIN.removeCallbacks(pendingClear);
        final ClipboardManager ref = cm;
        final String expected = text;
        pendingClear = () -> {
            try {
                if (Build.VERSION.SDK_INT >= 28) {
                    ClipData cur = ref.getPrimaryClip();
                    if (cur != null && cur.getItemCount() > 0) {
                        CharSequence now = cur.getItemAt(0).coerceToText(context);
                        if (now != null && expected.contentEquals(now)) {
                            ref.clearPrimaryClip();
                        }
                    } else {
                        ref.clearPrimaryClip();
                    }
                } else {
                    ref.setPrimaryClip(ClipData.newPlainText("", ""));
                }
            } catch (Exception ignored) {
            }
        };
        MAIN.postDelayed(pendingClear, CLEAR_AFTER_MS);
    }

    public static void clearNow(Context context) {
        if (pendingClear != null) {
            MAIN.removeCallbacks(pendingClear);
            pendingClear = null;
        }
        try {
            ClipboardManager cm = (ClipboardManager) context.getApplicationContext()
                    .getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm == null) return;
            if (Build.VERSION.SDK_INT >= 28) cm.clearPrimaryClip();
            else cm.setPrimaryClip(ClipData.newPlainText("", ""));
        } catch (Exception ignored) {
        }
    }
}
