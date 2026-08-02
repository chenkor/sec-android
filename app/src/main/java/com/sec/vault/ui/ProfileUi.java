package com.sec.vault.ui;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import com.sec.vault.SecApp;
import com.sec.vault.crypto.Identity;
import com.sec.vault.data.LocalStore;

import java.io.ByteArrayOutputStream;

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
        return Identicon.render(pubkeyHex == null ? "sec" : pubkeyHex, size);
    }

    public static byte[] compressAvatar(Bitmap src) {
        if (src == null) return null;
        int side = Math.min(src.getWidth(), src.getHeight());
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
        return Bitmap.createScaledBitmap(b, size, size, true);
    }
}
