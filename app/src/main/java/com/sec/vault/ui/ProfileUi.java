package com.sec.vault.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;

import com.sec.vault.SecApp;
import com.sec.vault.crypto.Identity;
import com.sec.vault.data.LocalStore;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;

/** Resolve display name / avatar for self and peers. */
public final class ProfileUi {
    private ProfileUi() {}

    public static String myName(Identity id) {
        if (id == null) return "@sec";
        LocalStore store = SecApp.get().store();
        if (store.isUnlocked()) {
            String n = store.getDisplayName();
            if (n != null && !n.isEmpty()) return n;
        }
        return Identicon.shortHandle(id.npub);
    }

    public static Bitmap myAvatar(Identity id, int size) {
        if (id == null) return Identicon.render("sec", size);
        LocalStore store = SecApp.get().store();
        if (store.isUnlocked()) {
            byte[] raw = store.getAvatarBytes();
            Bitmap custom = decodeSquare(raw, size);
            if (custom != null) return custom;
        }
        return Identicon.render(id.pubHex, size);
    }

    public static String nameFor(String pubkeyHex, String fallbackSeed) {
        LocalStore store = SecApp.get().store();
        Identity me = SecApp.get().nostr().identity();
        if (me != null && pubkeyHex != null && pubkeyHex.equals(me.pubHex)) {
            return myName(me);
        }
        if (store.isUnlocked()) {
            String n = store.peerName(pubkeyHex);
            if (n != null && !n.isEmpty()) return n;
            for (LocalStore.Contact c : store.contacts()) {
                if (pubkeyHex != null && pubkeyHex.equals(c.pubkey) && c.label != null && !c.label.isEmpty()) {
                    return c.label;
                }
            }
        }
        return Identicon.shortHandle(fallbackSeed != null ? fallbackSeed : pubkeyHex);
    }

    public static Bitmap avatarFor(String pubkeyHex, int size) {
        Identity me = SecApp.get().nostr().identity();
        if (me != null && pubkeyHex != null && pubkeyHex.equals(me.pubHex)) {
            return myAvatar(me, size);
        }
        LocalStore store = SecApp.get().store();
        if (store.isUnlocked() && pubkeyHex != null) {
            String b64 = store.peerAvatar(pubkeyHex);
            if (b64 != null && !b64.isEmpty()) {
                try {
                    Bitmap shared = decodeSquare(
                            android.util.Base64.decode(b64, android.util.Base64.NO_WRAP), size);
                    if (shared != null) return shared;
                } catch (Exception ignored) {
                }
            }
        }
        return Identicon.render(pubkeyHex == null ? "sec" : pubkeyHex, size);
    }

    /** Load + compress a gallery image without decoding the full-res bitmap on the UI thread. */
    public static byte[] avatarBytesFromUri(Context ctx, Uri uri) throws Exception {
        if (ctx == null || uri == null) throw new IllegalArgumentException("No image");
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        try (InputStream in = ctx.getContentResolver().openInputStream(uri)) {
            if (in == null) throw new IllegalStateException("Unreadable image");
            BitmapFactory.decodeStream(in, null, bounds);
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw new IllegalStateException("Unsupported format");
        }

        int maxSide = Math.max(bounds.outWidth, bounds.outHeight);
        int sample = 1;
        while (maxSide / sample > 1024) sample *= 2;

        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = sample;
        opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
        Bitmap bmp;
        try (InputStream in = ctx.getContentResolver().openInputStream(uri)) {
            if (in == null) throw new IllegalStateException("Unreadable image");
            bmp = BitmapFactory.decodeStream(in, null, opts);
        }
        if (bmp == null) throw new IllegalStateException("Unsupported format");
        try {
            byte[] data = compressAvatar(bmp);
            if (data == null || data.length == 0) {
                throw new IllegalStateException("Could not process image");
            }
            return data;
        } finally {
            bmp.recycle();
        }
    }

    public static byte[] compressAvatar(Bitmap src) {
        if (src == null) return null;
        int side = Math.min(src.getWidth(), src.getHeight());
        if (side <= 0) return null;
        int x = (src.getWidth() - side) / 2;
        int y = (src.getHeight() - side) / 2;
        Bitmap square = Bitmap.createBitmap(src, x, y, side, side);
        Bitmap scaled = Bitmap.createScaledBitmap(square, 256, 256, true);
        if (square != src && square != scaled) square.recycle();
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        scaled.compress(Bitmap.CompressFormat.JPEG, 82, bos);
        if (scaled != src) scaled.recycle();
        return bos.toByteArray();
    }

    private static Bitmap decodeSquare(byte[] raw, int size) {
        if (raw == null || raw.length == 0) return null;
        Bitmap b = BitmapFactory.decodeByteArray(raw, 0, raw.length);
        if (b == null) return null;
        if (b.getWidth() == size && b.getHeight() == size) return b;
        Bitmap scaled = Bitmap.createScaledBitmap(b, size, size, true);
        if (scaled != b) b.recycle();
        return scaled;
    }
}
