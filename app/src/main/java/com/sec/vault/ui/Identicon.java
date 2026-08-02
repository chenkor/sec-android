package com.sec.vault.ui;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;

/** Deterministic geometric avatar from a pubkey / npub. */
public final class Identicon {
    private Identicon() {}

    public static Bitmap render(String seed, int size) {
        if (seed == null) seed = "";
        int[] colors = palette(seed);
        Bitmap bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        p.setColor(colors[0]);
        c.drawRect(0, 0, size, size, p);

        float cell = size / 5f;
        p.setColor(colors[1]);
        boolean[][] grid = pattern(seed);
        for (int y = 0; y < 5; y++) {
            for (int x = 0; x < 5; x++) {
                if (!grid[y][x]) continue;
                float l = x * cell;
                float t = y * cell;
                c.drawRoundRect(new RectF(l + 2, t + 2, l + cell - 2, t + cell - 2), 6, 6, p);
            }
        }

        p.setColor(colors[2]);
        float cx = size / 2f;
        float cy = size / 2f;
        c.drawCircle(cx, cy, size * 0.16f, p);
        return bmp;
    }

    public static String shortHandle(String pubOrNpub) {
        if (pubOrNpub == null || pubOrNpub.isEmpty()) return "@sec";
        String s = pubOrNpub.startsWith("npub") ? pubOrNpub.substring(4) : pubOrNpub;
        if (s.length() < 8) return "@" + s;
        return "@" + s.substring(0, 4) + s.substring(s.length() - 4);
    }

    public static String shortKey(String value) {
        if (value == null) return "";
        if (value.length() <= 16) return value;
        return value.substring(0, 8) + "…" + value.substring(value.length() - 4);
    }

    private static boolean[][] pattern(String seed) {
        int h = seed.hashCode();
        boolean[][] g = new boolean[5][5];
        for (int y = 0; y < 5; y++) {
            for (int x = 0; x < 3; x++) {
                boolean on = ((h >>> (y * 3 + x)) & 1) == 1;
                g[y][x] = on;
                g[y][4 - x] = on;
            }
        }
        return g;
    }

    private static int[] palette(String seed) {
        int h = Math.abs(seed.hashCode());
        // Avoid purple/cream AI defaults — charcoal bases + acid / amber / ice accents.
        int[] accents = {
                0xFF3DFF9A, // acid
                0xFFFFB020, // amber
                0xFF5CE1FF, // ice
                0xFFFF6B4A, // coral
                0xFFE8FF57  // lime
        };
        int accent = accents[h % accents.length];
        int base = 0xFF101410;
        int mid = mix(accent, 0xFF1A221C, 0.55f);
        return new int[]{base, mid, accent};
    }

    private static int mix(int a, int b, float t) {
        int ar = (a >> 16) & 0xff, ag = (a >> 8) & 0xff, ab = a & 0xff;
        int br = (b >> 16) & 0xff, bg = (b >> 8) & 0xff, bb = b & 0xff;
        int r = (int) (ar + (br - ar) * t);
        int g = (int) (ag + (bg - ag) * t);
        int bl = (int) (ab + (bb - ab) * t);
        return 0xFF000000 | (r << 16) | (g << 8) | bl;
    }
}
