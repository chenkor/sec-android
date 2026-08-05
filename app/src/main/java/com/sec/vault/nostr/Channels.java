package com.sec.vault.nostr;

import android.content.Context;

import androidx.annotation.DrawableRes;
import androidx.annotation.Nullable;

import com.sec.vault.R;
import com.sec.vault.data.LocalStore;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * User-created private channels (Telegram-style).
 * No built-in rooms. Join only via explicit invite.
 */
public final class Channels {
    public static final String DEFAULT_ID = "general"; // legacy fallback for untagged posts
    public static final String TAG_PREFIX = "sec-cat-";
    private static final Pattern ID_OK = Pattern.compile("^[a-z0-9][a-z0-9-]{1,31}$");

    public static final class Def {
        public final String id;
        public final String tag;
        public final String title;
        @DrawableRes public final int iconRes;
        public final int memberCount;

        public Def(String id, String title, int memberCount) {
            this.id = id;
            this.tag = tagFor(id);
            this.title = title == null || title.isEmpty() ? id : title;
            this.iconRes = R.drawable.ic_channels;
            this.memberCount = memberCount;
        }

        public String title(Context ctx) {
            return title;
        }

        public String description(Context ctx) {
            if (ctx == null) return "";
            if (memberCount <= 1) return ctx.getString(R.string.channel_members_solo);
            return ctx.getString(R.string.channel_members_n, memberCount);
        }
    }

    private Channels() {}

    public static List<Def> all(LocalStore store) {
        List<Def> out = new ArrayList<>();
        if (store == null) return out;
        for (LocalStore.ChannelRec c : store.channels()) {
            if (c == null || c.id == null) continue;
            int n = c.members == null ? 0 : c.members.size();
            out.add(new Def(c.id, c.title, n));
        }
        return out;
    }

    public static Def byId(String id, LocalStore store) {
        if (store != null) {
            LocalStore.ChannelRec c = store.channel(id);
            if (c != null) {
                int n = c.members == null ? 0 : c.members.size();
                return new Def(c.id, c.title, n);
            }
        }
        if (isValidId(id)) return new Def(id, id, 0);
        return new Def("unknown", "?", 0);
    }

    /** @deprecated */
    @Deprecated
    public static List<Def> all() {
        return new ArrayList<>();
    }

    /** @deprecated */
    @Deprecated
    public static Def byId(String id) {
        return byId(id, null);
    }

    public static String tagFor(String id) {
        String safe = isValidId(id) ? id : "x";
        return TAG_PREFIX + safe;
    }

    public static boolean isValidId(String id) {
        return id != null && ID_OK.matcher(id).matches();
    }

    public static boolean isBuiltin(String id) {
        return false;
    }

    public static String categoryOf(NostrEvent e) {
        if (e == null) return DEFAULT_ID;
        for (String t : e.allTags("t")) {
            if (t != null && t.startsWith(TAG_PREFIX)) {
                String id = t.substring(TAG_PREFIX.length());
                if (isValidId(id)) return id;
            }
        }
        return DEFAULT_ID;
    }

    @Nullable
    public static String nameOf(NostrEvent e) {
        if (e == null) return null;
        List<String> names = e.allTags("cn");
        if (names.isEmpty()) return null;
        String n = names.get(0);
        return n == null || n.trim().isEmpty() ? null : n.trim();
    }

    /** Room id from {@code rn} tag; untagged posts map to {@link #DEFAULT_ID}. */
    public static String roomOf(NostrEvent e) {
        if (e == null) return DEFAULT_ID;
        String rn = e.firstTag("rn");
        if (rn != null) {
            String id = rn.trim();
            if (id.length() > 32) id = id.substring(0, 32);
            if (isValidId(id)) return id;
        }
        return DEFAULT_ID;
    }

    @Nullable
    public static String roomTitleOf(NostrEvent e) {
        if (e == null) return null;
        String rt = e.firstTag("rt");
        if (rt != null && !rt.trim().isEmpty()) {
            String t = rt.trim();
            return t.length() > 64 ? t.substring(0, 64) : t;
        }
        return null;
    }

    /** Unique room id within a server's existing rooms. */
    public static String uniqueRoomId(String title, List<LocalStore.Room> existing) {
        String base = slugify(title);
        if (!roomExists(base, existing)) return base;
        for (int i = 2; i < 100; i++) {
            String suffix = "-" + i;
            String cand = base;
            if (cand.length() + suffix.length() > 32) {
                cand = cand.substring(0, 32 - suffix.length());
            }
            cand = cand + suffix;
            if (isValidId(cand) && !roomExists(cand, existing)) return cand;
        }
        return base + "-" + Long.toString(System.currentTimeMillis() % 100000, 36);
    }

    private static boolean roomExists(String id, List<LocalStore.Room> rooms) {
        if (rooms == null || id == null) return false;
        for (LocalStore.Room r : rooms) {
            if (r != null && id.equals(r.id)) return true;
        }
        return false;
    }

    public static String slugify(String title) {
        if (title == null) return "";
        String n = Normalizer.normalize(title.trim(), Normalizer.Form.NFD)
               .replaceAll("\\p{M}+", "");
        n = n.toLowerCase(Locale.ROOT)
               .replaceAll("[^a-z0-9]+", "-")
               .replaceAll("^-+|-+$", "");
        if (n.length() < 2) n = "chan";
        if (n.length() > 28) n = n.substring(0, 28).replaceAll("-+$", "");
        if (!isValidId(n)) n = "chan";
        return n;
    }

    public static String uniqueId(String title, LocalStore store) {
        String base = slugify(title);
        if (!exists(base, store)) return base;
        for (int i = 2; i < 100; i++) {
            String suffix = "-" + i;
            String cand = base;
            if (cand.length() + suffix.length() > 32) {
                cand = cand.substring(0, 32 - suffix.length());
            }
            cand = cand + suffix;
            if (isValidId(cand) && !exists(cand, store)) return cand;
        }
        return base + "-" + Long.toString(System.currentTimeMillis() % 100000, 36);
    }

    private static boolean exists(String id, LocalStore store) {
        if (store == null) return false;
        return store.channel(id) != null || store.isChannelHidden(id);
    }
}
