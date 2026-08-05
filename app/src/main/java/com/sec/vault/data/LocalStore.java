package com.sec.vault.data;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.annotation.Nullable;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import com.sec.vault.crypto.AesGcm;
import com.sec.vault.nostr.Channels;
import com.sec.vault.nostr.GiftWrap;
import com.sec.vault.nostr.MsgCodec;
import com.sec.vault.nostr.NostrEvent;

import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Sensitive cache is sealed with the vault data-key.
 * While locked (no session key), reads return empty. Ciphertext stays undecryptable.
 */
public final class LocalStore {
    /** Minimal default set. Less IP fan-out. User can edit. */
    public static final String[] DEFAULT_RELAYS = new String[]{
            "wss://relay.damus.io",
            "wss://nos.lol",
            "wss://relay.primal.net"
    };

    /** One-tap hardened preset (same hosts for now; prefer Tor path). */
    public static final String[] HARDENED_RELAYS = new String[]{
            "wss://relay.damus.io",
            "wss://nos.lol",
            "wss://relay.primal.net"
    };

    public static class Contact {
        public String pubkey;
        public String npub;
        public String label;
        public long addedAt;
        public long lastTs;
        public String lastText;
        /** Optional private relay hint (wss://) for this peer. */
        public String relayUrl;
    }

    /** Disposable identity circle (priv sealed inside LocalStore). */
    public static class Circle {
        public String pubHex;
        public String npub;
        public String label;
        public String privB64;
        public long createdAt;
        /** Ask fingerprint again when switching into this account. */
        public boolean requireBio;
        /** Ask password again when switching into this account. */
        public boolean requirePassword;
    }

    public static class ChatMessage {
        public String id;
        public String peer;
        public String text;
        public long ts;
        public String direction;
        /** text | voice | (null → text) */
        public String kind;
        /** sent | read. Outbound delivery/read markers */
        public String status;
        /** Absolute path to local voice note audio (.ogg Opus or.m4a AAC) */
        public String audioPath;
    }

    /** Private server (invite-only). Code still says channel for wire/storage keys. */
    public static class ChannelRec {
        public String id;
        public String title;
        public long addedAt;
        /** Hex pubkeys of accepted members (includes self). */
        public List<String> members = new ArrayList<>();
        public String ownerPub;
        /** Staff pubkey (desktop server role). Falls back to ownerPub when empty. */
        public String staff;
        public List<String> admins = new ArrayList<>();
        public List<String> bans = new ArrayList<>();
        public List<String> mutes = new ArrayList<>();
        /** Text rooms inside the server (desktop parity). Always at least {@code general}. */
        public List<Room> rooms = new ArrayList<>();
    }

    /** A text room under a server. */
    public static class Room {
        public String id;
        public String title;

        public Room() {}

        public Room(String id, String title) {
            this.id = id;
            this.title = title;
        }
    }

    /** Inbound channel invite waiting for accept/decline. */
    public static class ChanInvite {
        public String id;
        public String title;
        public String fromPub;
        public long ts;
    }

    private final SharedPreferences prefs;
    private final Gson gson = new Gson();
    private byte[] sessionKey;
    private String ns = "";

    public LocalStore(Context context) {
        prefs = context.getSharedPreferences("sec_local_sealed", Context.MODE_PRIVATE);
        // Never keep active pubkey in plaintext prefs. Restored on unlock via bindIdentity.
        ns = "";
        prefs.edit().remove("active_ns").apply();
        // One-shot harden: Tor on + no clearnet unless user later opts out.
        if (!prefs.getBoolean("tor_hardened_v1", false)) {
            prefs.edit()
                   .putBoolean("tor_enabled", true)
                   .putBoolean("tor_only", true)
                   .putBoolean("tor_hardened_v1", true)
                   .apply();
        }
    }

    public void unlock(byte[] dataKey) {
        sessionKey = dataKey;
        migratePlainRelaysIfNeeded();
    }

    public void lock() {
        AesGcm.wipe(sessionKey);
        sessionKey = null;
        ns = "";
    }

    /** Scope sealed data per identity (disposable circles). */
    public void bindIdentity(String pubHex) {
        String next = pubHex == null ? "" : pubHex.toLowerCase();
        if (next.equals(ns)) return;
        if (ns.isEmpty() && !next.isEmpty() && !prefs.getBoolean("ns_migrated", false)) {
            migrateLegacyNamespace(next);
        }
        ns = next;
        // Do not persist active_ns in plaintext.
    }

    /** Delete all sealed keys for a circle namespace + voice files for that id prefix. */
    public void purgeNamespace(String pubHex) {
        if (pubHex == null || pubHex.isEmpty()) return;
        String prefix = "enc_" + pubHex.toLowerCase() + "|";
        SharedPreferences.Editor ed = prefs.edit();
        for (String key : prefs.getAll().keySet()) {
            if (key != null && key.startsWith(prefix)) ed.remove(key);
        }
        ed.apply();
    }

    public String namespace() {
        return ns;
    }

    private void migrateLegacyNamespace(String toNs) {
        String[] keys = new String[]{
                "feed", "inbox", "contacts", "outbox", "display_name", "avatar_b64",
                "peer_names", "dm_read", "channel_read",
                "channels_custom", "channels_hidden", "feed_purged", "chan_invites"
        };
        SharedPreferences.Editor ed = prefs.edit();
        for (String key : keys) {
            String legacy = prefs.getString("enc_" + key, null);
            if (legacy != null) {
                ed.putString("enc_" + toNs + "|" + key, legacy);
            }
        }
        ed.putBoolean("ns_migrated", true).apply();
    }

    private String sk(String key) {
        if (ns == null || ns.isEmpty()) return key;
        return ns + "|" + key;
    }

    public boolean isUnlocked() {
        return sessionKey != null;
    }

    public List<String> relays() {
        if (isUnlocked()) {
            try {
                String sealed = readSealedGlobal("relays", null);
                if (sealed != null && !sealed.isEmpty()) {
                    List<String> saved = gson.fromJson(sealed, new TypeToken<List<String>>(){}.getType());
                    if (saved != null && !saved.isEmpty()) return cleanRelayList(saved);
                }
            } catch (Exception ignored) {
            }
        }
        // Legacy plaintext fallback (migrated on unlock)
        String raw = readPlain("relays_plain", null);
        if (raw != null && !raw.isEmpty()) {
            List<String> saved = gson.fromJson(raw, new TypeToken<List<String>>(){}.getType());
            if (saved != null && !saved.isEmpty()) return cleanRelayList(saved);
        }
        List<String> out = new ArrayList<>();
        for (String r : DEFAULT_RELAYS) out.add(r);
        return out;
    }

    public void setRelays(List<String> list) {
        List<String> clean = cleanRelayList(list);
        if (isUnlocked()) {
            writeSealedGlobal("relays", gson.toJson(clean));
            prefs.edit().remove("relays_plain").apply();
        } else {
            prefs.edit().putString("relays_plain", gson.toJson(clean)).apply();
        }
    }

    private static List<String> cleanRelayList(List<String> list) {
        List<String> clean = new ArrayList<>();
        if (list != null) {
            for (String r : list) {
                if (r == null) continue;
                String t = r.trim();
                if (!t.isEmpty() && !clean.contains(t)) clean.add(t);
            }
        }
        return clean;
    }

    private void migratePlainRelaysIfNeeded() {
        if (!isUnlocked()) return;
        String plain = readPlain("relays_plain", null);
        if (plain == null || plain.isEmpty()) return;
        try {
            String existing = prefs.getString("enc_global_relays", null);
            if (existing == null) {
                writeSealedGlobal("relays", plain);
            }
            prefs.edit().remove("relays_plain").apply();
        } catch (Exception ignored) {
        }
    }

    public String torBridges() {
        return prefs.getString("tor_bridges", "");
    }

    public void setTorBridges(String bridges) {
        prefs.edit().putString("tor_bridges", bridges == null ? "" : bridges).apply();
    }

    public boolean isStealthLauncher() {
        return prefs.getBoolean("stealth_launcher", false);
    }

    public void setStealthLauncher(boolean on) {
        prefs.edit().putBoolean("stealth_launcher", on).apply();
    }

    public boolean stealthQuiet() {
        return prefs.getBoolean("stealth_quiet", true);
    }

    public boolean isTorEnabled() {
        return prefs.getBoolean("tor_enabled", true);
    }

    public void setTorEnabled(boolean on) {
        prefs.edit().putBoolean("tor_enabled", on).apply();
    }

    public boolean isTorOnly() {
        return prefs.getBoolean("tor_only", true);
    }

    /** Session DEK while unlocked. Null when locked. Caller must not retain after lock. */
    @Nullable
    public byte[] sessionKey() {
        return sessionKey;
    }

    public void setTorOnly(boolean on) {
        prefs.edit().putBoolean("tor_only", on).apply();
    }

    public String torHost() {
        String h = prefs.getString("tor_host", "127.0.0.1");
        return h == null || h.isEmpty() ? "127.0.0.1" : h;
    }

    /** Orbot SOCKS port (fallback). */
    public int torPort() {
        return prefs.getInt("tor_port", 9050);
    }

    /** Orbot HTTP CONNECT port. Preferred for OkHttp WSS. */
    public int torHttpPort() {
        return prefs.getInt("tor_http_port", 8118);
    }

    public void setTorEndpoint(String host, int port) {
        prefs.edit()
               .putString("tor_host", host == null ? "127.0.0.1" : host)
               .putInt("tor_port", port > 0 ? port : 9050)
               .apply();
    }

    public boolean isPinningEnabled() {
        return prefs.getBoolean("pinning_enabled", true);
    }

    public void setPinningEnabled(boolean on) {
        prefs.edit().putBoolean("pinning_enabled", on).apply();
    }

    public Map<String, String> relayPins() {
        Map<String, String> out = new HashMap<>();
        String raw = readPlain("relay_pins", "{}");
        try {
            JSONObject o = new JSONObject(raw == null ? "{}" : raw);
            Iterator<String> keys = o.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                out.put(k.toLowerCase(), o.optString(k, ""));
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    public void putRelayPin(String host, String pinB64) {
        if (host == null || pinB64 == null) return;
        try {
            JSONObject o = new JSONObject(readPlain("relay_pins", "{}"));
            o.put(host.toLowerCase(), pinB64);
            prefs.edit().putString("relay_pins", o.toString()).apply();
        } catch (Exception ignored) {
        }
    }

    public void clearRelayPins() {
        prefs.edit().remove("relay_pins").apply();
    }

    /** Idle / background auto-lock delay in seconds. 0 = never auto-lock. */
    public int autoLockSeconds() {
        return prefs.getInt("autolock_sec", 0);
    }

    public void setAutoLockSeconds(int sec) {
        prefs.edit().putInt("autolock_sec", Math.max(0, sec)).apply();
    }

    public void saveActivePriv(byte[] priv) {
        requireUnlocked();
        if (priv == null || priv.length != 32) return;
        writeSealedGlobal("active_priv_b64", Base64.encodeToString(priv, Base64.NO_WRAP));
    }

    public byte[] loadActivePriv() {
        if (!isUnlocked()) return null;
        String b64 = readSealedGlobal("active_priv_b64", "");
        if (b64 == null || b64.isEmpty()) return null;
        try {
            byte[] p = Base64.decode(b64, Base64.NO_WRAP);
            return p.length == 32 ? p : null;
        } catch (Exception e) {
            return null;
        }
    }

    public List<Circle> circles() {
        if (!isUnlocked()) return new ArrayList<>();
        String raw = readSealedGlobal("circles", "[]");
        Type t = new TypeToken<List<Circle>>(){}.getType();
        List<Circle> list = gson.fromJson(raw, t);
        return list == null ? new ArrayList<>() : list;
    }

    public void saveCircles(List<Circle> list) {
        requireUnlocked();
        writeSealedGlobal("circles", gson.toJson(list == null ? new ArrayList<>() : list));
    }

    public void upsertCircle(Circle c) {
        requireUnlocked();
        List<Circle> list = circles();
        boolean found = false;
        for (int i = 0; i < list.size(); i++) {
            if (c.pubHex != null && c.pubHex.equalsIgnoreCase(list.get(i).pubHex)) {
                list.set(i, c);
                found = true;
                break;
            }
        }
        if (!found) list.add(c);
        saveCircles(list);
    }

    public Circle removeCircle(String pubHex) {
        requireUnlocked();
        List<Circle> list = circles();
        Circle removed = null;
        for (int i = list.size() - 1; i >= 0; i--) {
            if (pubHex != null && pubHex.equalsIgnoreCase(list.get(i).pubHex)) {
                removed = list.remove(i);
            }
        }
        saveCircles(list);
        return removed;
    }

    public List<NostrEvent> feed() {
        return feedAll();
    }

    public List<NostrEvent> feedAll() {
        return loadEvents("feed");
    }

    /** Newest-first posts for a channel category (legacy untagged → general). */
    public List<NostrEvent> feed(String categoryId) {
        String cat = Channels.isValidId(categoryId) ? categoryId : Channels.DEFAULT_ID;
        List<NostrEvent> out = new ArrayList<>();
        for (NostrEvent e : feedAll()) {
            if (e != null && e.id != null && isFeedPurged(e.id)) continue;
            if (cat.equals(Channels.categoryOf(e))) out.add(e);
        }
        return out;
    }

    /** Newest-first posts for one room inside a server (untagged → general). */
    public List<NostrEvent> feed(String categoryId, String roomId) {
        String cat = Channels.isValidId(categoryId) ? categoryId : Channels.DEFAULT_ID;
        String room = Channels.isValidId(roomId) ? roomId : Channels.DEFAULT_ID;
        List<NostrEvent> out = new ArrayList<>();
        for (NostrEvent e : feedAll()) {
            if (e != null && e.id != null && isFeedPurged(e.id)) continue;
            if (!cat.equals(Channels.categoryOf(e))) continue;
            if (!room.equals(Channels.roomOf(e))) continue;
            out.add(e);
        }
        return out;
    }

    public NostrEvent latestInCategory(String categoryId) {
        List<NostrEvent> list = feed(categoryId);
        return list.isEmpty() ? null : list.get(0);
    }

    public NostrEvent latestInRoom(String categoryId, String roomId) {
        List<NostrEvent> list = feed(categoryId, roomId);
        return list.isEmpty() ? null : list.get(0);
    }

    public void addFeed(NostrEvent e) {
        requireUnlocked();
        if (e == null || e.id == null) return;
        if (isFeedPurged(e.id)) return;
        // Drop legacy public channel fingerprint posts from network era.
        if (e.hasTag("t", NostrEvent.CHANNEL) || e.hasTag("client", "sec-android")) return;
        if (e.kind != 0 && e.kind != GiftWrap.KIND_ANNOUNCE && e.kind != 1) return;
        List<NostrEvent> list = feedAll();
        for (NostrEvent x : list) if (e.id.equals(x.id)) return;
        list.add(0, e);
        if (list.size() > 400) list = new ArrayList<>(list.subList(0, 400));
        saveEvents("feed", list);
    }

    // ── Channels (local registry) ──────────────────────────────────────

    public List<ChannelRec> channels() {
        if (!isUnlocked()) return new ArrayList<>();
        String raw = readSealed("channels_custom", "[]");
        Type t = new TypeToken<List<ChannelRec>>(){}.getType();
        List<ChannelRec> list = gson.fromJson(raw, t);
        if (list == null) return new ArrayList<>();
        for (ChannelRec c : list) {
            normalizeChannel(c);
        }
        return list;
    }

    private static void normalizeChannel(ChannelRec c) {
        if (c == null) return;
        if (c.members == null) c.members = new ArrayList<>();
        if (c.admins == null) c.admins = new ArrayList<>();
        if (c.bans == null) c.bans = new ArrayList<>();
        if (c.mutes == null) c.mutes = new ArrayList<>();
        if (c.rooms == null) c.rooms = new ArrayList<>();
        if (c.rooms.isEmpty()) {
            c.rooms.add(new Room("general", "general"));
        } else {
            // Drop broken room rows; keep order.
            List<Room> cleaned = new ArrayList<>();
            LinkedHashSet<String> seen = new LinkedHashSet<>();
            for (Room r : c.rooms) {
                if (r == null || r.id == null) continue;
                String id = r.id.trim();
                if (!Channels.isValidId(id) || seen.contains(id)) continue;
                seen.add(id);
                String title = r.title == null || r.title.trim().isEmpty() ? id : r.title.trim();
                if (title.length() > 48) title = title.substring(0, 48);
                cleaned.add(new Room(id, title));
            }
            if (cleaned.isEmpty()) cleaned.add(new Room("general", "general"));
            c.rooms = cleaned;
        }
        if ((c.staff == null || c.staff.isEmpty()) && c.ownerPub != null && !c.ownerPub.isEmpty()) {
            c.staff = c.ownerPub.toLowerCase();
        }
    }

    /** Staff pubkey for a channel; ownerPub is the legacy fallback. */
    public static String channelStaff(ChannelRec c) {
        if (c == null) return "";
        if (c.staff != null && c.staff.length() == 64) return c.staff.toLowerCase();
        if (c.ownerPub != null && c.ownerPub.length() == 64) return c.ownerPub.toLowerCase();
        return "";
    }

    private static boolean pubEq(String a, String b) {
        return a != null && b != null && a.equalsIgnoreCase(b);
    }

    private static boolean listHasPub(List<String> list, String pub) {
        if (list == null || pub == null) return false;
        for (String x : list) if (pubEq(x, pub)) return true;
        return false;
    }

    private static void listRemovePub(List<String> list, String pub) {
        if (list == null || pub == null) return;
        list.removeIf(x -> pubEq(x, pub));
    }

    public static boolean canChannelMod(ChannelRec c, String pub) {
        if (c == null || pub == null) return false;
        String p = pub.toLowerCase();
        if (pubEq(channelStaff(c), p)) return true;
        return listHasPub(c.admins, p);
    }

    public boolean canModChannel(String channelId, String pub) {
        return canChannelMod(channel(channelId), pub);
    }

    public boolean isChannelStaff(String channelId, String pub) {
        ChannelRec c = channel(channelId);
        return c != null && pubEq(channelStaff(c), pub);
    }

    public boolean isChannelMuted(String channelId, String pub) {
        ChannelRec c = channel(channelId);
        return c != null && listHasPub(c.mutes, pub);
    }

    public boolean isChannelBanned(String channelId, String pub) {
        ChannelRec c = channel(channelId);
        return c != null && listHasPub(c.bans, pub);
    }

    public List<Room> channelRooms(String channelId) {
        ChannelRec c = channel(channelId);
        if (c == null) return new ArrayList<>();
        normalizeChannel(c);
        return new ArrayList<>(c.rooms);
    }

    @androidx.annotation.Nullable
    public Room channelRoom(String channelId, String roomId) {
        for (Room r : channelRooms(channelId)) {
            if (r != null && roomId != null && roomId.equals(r.id)) return r;
        }
        return null;
    }

    public String defaultRoomId(String channelId) {
        List<Room> rooms = channelRooms(channelId);
        if (!rooms.isEmpty() && rooms.get(0) != null && rooms.get(0).id != null) {
            return rooms.get(0).id;
        }
        return Channels.DEFAULT_ID;
    }

    /**
     * Staff/Admin: add a text room and persist. Does not broadcast. Caller sends CR.
     */
    public Room createRoom(String channelId, String title, String actorPub) {
        requireUnlocked();
        ChannelRec c = null;
        List<ChannelRec> list = channels();
        for (ChannelRec x : list) {
            if (x != null && channelId != null && channelId.equals(x.id)) {
                c = x;
                break;
            }
        }
        if (c == null) throw new IllegalArgumentException("Server not found");
        if (!canChannelMod(c, actorPub)) {
            throw new IllegalArgumentException("Only Staff or Admins can create channels");
        }
        String name = title == null ? "" : title.trim();
        if (name.isEmpty()) throw new IllegalArgumentException("Name required");
        if (name.length() > 48) name = name.substring(0, 48);
        normalizeChannel(c);
        String id = Channels.uniqueRoomId(name, c.rooms);
        if (!Channels.isValidId(id)) throw new IllegalArgumentException("Invalid channel id");
        Room room = new Room(id, name);
        c.rooms.add(room);
        saveChannels(list);
        return room;
    }

    /** @deprecated use {@link #channels()} */
    @Deprecated
    public List<ChannelRec> customChannels() {
        return channels();
    }

    private void saveChannels(List<ChannelRec> list) {
        writeSealed("channels_custom", gson.toJson(list));
    }

    @androidx.annotation.Nullable
    public ChannelRec channel(String id) {
        if (id == null) return null;
        for (ChannelRec c : channels()) {
            if (c != null && id.equals(c.id)) return c;
        }
        return null;
    }

    public String channelTitle(String id) {
        ChannelRec c = channel(id);
        if (c != null && c.title != null && !c.title.isEmpty()) return c.title;
        return id == null ? "?" : id;
    }

    public boolean isChannelMember(String channelId) {
        return channel(channelId) != null;
    }

    /** Legacy custom channels had no members list. Treat owner/self as member. */
    public void ensureSelfOnChannels(String myPubHex) {
        if (!isUnlocked() || myPubHex == null || myPubHex.length() != 64) return;
        List<ChannelRec> list = channels();
        boolean dirty = false;
        for (ChannelRec c : list) {
            if (c == null) continue;
            if (c.members == null) {
                c.members = new ArrayList<>();
                dirty = true;
            }
            if (c.members.isEmpty()) {
                ensureMember(c, myPubHex);
                dirty = true;
            }
        }
        if (dirty) saveChannels(list);
    }

    public List<String> channelMembers(String channelId) {
        ChannelRec c = channel(channelId);
        if (c == null || c.members == null) return new ArrayList<>();
        return new ArrayList<>(c.members);
    }

    /** Create a private channel with only the creator as member. */
    public ChannelRec createChannel(String title, String myPubHex) {
        requireUnlocked();
        String name = title == null ? "" : title.trim();
        if (name.isEmpty()) throw new IllegalArgumentException("Name required");
        if (name.length() > 48) name = name.substring(0, 48);
        String id = Channels.uniqueId(name, this);
        Set<String> hidden = channelHidden();
        hidden.remove(id);
        writeStringSet("channels_hidden", hidden);

        List<ChannelRec> list = channels();
        list.removeIf(c -> c != null && id.equals(c.id));
        ChannelRec rec = new ChannelRec();
        rec.id = id;
        rec.title = name;
        rec.addedAt = System.currentTimeMillis();
        rec.ownerPub = myPubHex == null ? "" : myPubHex.toLowerCase();
        rec.staff = rec.ownerPub;
        rec.members = new ArrayList<>();
        rec.admins = new ArrayList<>();
        rec.bans = new ArrayList<>();
        rec.mutes = new ArrayList<>();
        rec.rooms = new ArrayList<>();
        rec.rooms.add(new Room("general", "general"));
        if (myPubHex != null && myPubHex.length() == 64) {
            rec.members.add(myPubHex.toLowerCase());
        }
        list.add(0, rec);
        saveChannels(list);
        return rec;
    }

    /** Join a channel after accepting an invite. */
    public ChannelRec joinChannel(String id, String title, String myPub, String inviterPub) {
        requireUnlocked();
        if (!Channels.isValidId(id)) throw new IllegalArgumentException("Invalid channel");
        Set<String> hidden = channelHidden();
        hidden.remove(id);
        writeStringSet("channels_hidden", hidden);

        List<ChannelRec> list = channels();
        for (ChannelRec c : list) {
            if (c != null && id.equals(c.id)) {
                ensureMember(c, myPub);
                ensureMember(c, inviterPub);
                if ((c.staff == null || c.staff.isEmpty()) && inviterPub != null) {
                    c.staff = inviterPub.toLowerCase();
                }
                if ((c.ownerPub == null || c.ownerPub.isEmpty()) && inviterPub != null) {
                    c.ownerPub = inviterPub.toLowerCase();
                }
                if (title != null && !title.trim().isEmpty()) c.title = title.trim();
                normalizeChannel(c);
                saveChannels(list);
                return c;
            }
        }
        ChannelRec rec = new ChannelRec();
        rec.id = id;
        rec.title = (title != null && !title.trim().isEmpty()) ? title.trim() : id;
        rec.addedAt = System.currentTimeMillis();
        rec.ownerPub = inviterPub == null ? "" : inviterPub.toLowerCase();
        rec.staff = rec.ownerPub;
        rec.members = new ArrayList<>();
        rec.admins = new ArrayList<>();
        rec.bans = new ArrayList<>();
        rec.mutes = new ArrayList<>();
        rec.rooms = new ArrayList<>();
        rec.rooms.add(new Room("general", "general"));
        ensureMember(rec, myPub);
        ensureMember(rec, inviterPub);
        list.add(0, rec);
        saveChannels(list);
        return rec;
    }

    /** Inviter side: peer accepted. Add to members so future posts reach them. */
    public void addChannelMember(String channelId, String peerPub) {
        requireUnlocked();
        List<ChannelRec> list = channels();
        for (ChannelRec c : list) {
            if (c != null && channelId.equals(c.id)) {
                if (listHasPub(c.bans, peerPub)) return;
                ensureMember(c, peerPub);
                saveChannels(list);
                return;
            }
        }
    }

    private static void ensureMember(ChannelRec c, String pub) {
        if (c == null || pub == null || pub.length() != 64) return;
        String p = pub.toLowerCase();
        if (c.members == null) c.members = new ArrayList<>();
        if (!c.members.contains(p)) c.members.add(p);
    }

    /**
     * Apply a trusted CS: role-sync frame. Returns true when local state changed.
     * Trust: sender is current staff/admin, or matches the sync's claimed staff
     * (covers the first sync after invite accept).
     */
    public boolean applyChanSync(MsgCodec.ChanSync sync, String fromPub) {
        requireUnlocked();
        if (sync == null || fromPub == null) return false;
        List<ChannelRec> list = channels();
        for (ChannelRec c : list) {
            if (c == null || !sync.id.equals(c.id)) continue;
            String from = fromPub.toLowerCase();
            String curStaff = channelStaff(c);
            if (!pubEq(curStaff, from) && !canChannelMod(c, from) && !pubEq(sync.staff, from)) {
                return false;
            }
            c.staff = sync.staff;
            c.ownerPub = sync.staff;
            c.admins = new ArrayList<>();
            for (String a : sync.admins) {
                if (!pubEq(a, sync.staff)) c.admins.add(a);
            }
            c.bans = new ArrayList<>(sync.bans);
            c.mutes = new ArrayList<>(sync.mutes);
            LinkedHashSet<String> merged = new LinkedHashSet<>();
            if (c.members != null) merged.addAll(c.members);
            if (sync.members != null) merged.addAll(sync.members);
            merged.add(sync.staff);
            c.members = new ArrayList<>();
            for (String p : merged) {
                if (p != null && !listHasPub(c.bans, p)) c.members.add(p.toLowerCase());
            }
            if (sync.rooms != null && !sync.rooms.isEmpty()) {
                LinkedHashMap<String, Room> byId = new LinkedHashMap<>();
                if (c.rooms != null) {
                    for (Room r : c.rooms) {
                        if (r != null && r.id != null) byId.put(r.id, r);
                    }
                }
                for (Room r : sync.rooms) {
                    if (r != null && r.id != null) byId.put(r.id, r);
                }
                c.rooms = new ArrayList<>(byId.values());
            }
            normalizeChannel(c);
            saveChannels(list);
            return true;
        }
        return false;
    }

    /** Apply a CR:add room frame from staff/admin. */
    public boolean applyChanRoomAdd(MsgCodec.ChanRoomAdd add, String fromPub) {
        requireUnlocked();
        if (add == null || fromPub == null) return false;
        List<ChannelRec> list = channels();
        for (ChannelRec c : list) {
            if (c == null || !add.serverId.equals(c.id)) continue;
            if (!canChannelMod(c, fromPub)) return false;
            normalizeChannel(c);
            for (Room r : c.rooms) {
                if (r != null && add.roomId.equals(r.id)) return false;
            }
            c.rooms.add(new Room(add.roomId, add.title));
            saveChannels(list);
            return true;
        }
        return false;
    }

    /**
     * Apply a CM: moderation frame. Returns "removed" if this device lost the
     * channel (kick/ban targeting self), "ok" if applied, or null if ignored.
     */
    public String applyChanMod(MsgCodec.ChanMod mod, String fromPub, String myPub) {
        requireUnlocked();
        if (mod == null || fromPub == null) return null;
        List<ChannelRec> list = channels();
        ChannelRec ch = null;
        for (ChannelRec c : list) {
            if (c != null && mod.id.equals(c.id)) {
                ch = c;
                break;
            }
        }
        String me = myPub == null ? "" : myPub.toLowerCase();
        if (ch == null) {
            if ("delete".equals(mod.op)) return "removed";
            if (pubEq(mod.target, me) && ("kick".equals(mod.op) || "ban".equals(mod.op))) {
                // Already gone locally; still treat as removed for UI.
                return "removed";
            }
            return null;
        }
        if (!canChannelMod(ch, fromPub)) return null;
        String staff = channelStaff(ch);
        String from = fromPub.toLowerCase();
        boolean fromStaff = pubEq(staff, from);
        boolean targetStaff = pubEq(staff, mod.target);
        boolean targetAdmin = listHasPub(ch.admins, mod.target);

        if ("transfer".equals(mod.op)) {
            if (!fromStaff) return null;
            if (targetStaff) return null;
            if (!listHasPub(ch.members, mod.target)) return null;
            ch.staff = mod.target.toLowerCase();
            ch.ownerPub = ch.staff;
            listRemovePub(ch.admins, mod.target);
            saveChannels(list);
            return "ok";
        }
        if ("delete".equals(mod.op)) {
            if (!fromStaff) return null;
            deleteChannelLocal(mod.id);
            return "removed";
        }

        if ("admin".equals(mod.op) || "unadmin".equals(mod.op)) {
            if (!fromStaff) return null;
            if (targetStaff) return null;
            if ("admin".equals(mod.op)) {
                if (!listHasPub(ch.members, mod.target)) return null;
                if (!listHasPub(ch.admins, mod.target)) ch.admins.add(mod.target.toLowerCase());
            } else {
                listRemovePub(ch.admins, mod.target);
            }
            saveChannels(list);
            return "ok";
        }

        if (!fromStaff && targetAdmin && !"unban".equals(mod.op)) return null;
        if (targetStaff) return null;

        switch (mod.op) {
            case "kick":
                listRemovePub(ch.members, mod.target);
                listRemovePub(ch.admins, mod.target);
                listRemovePub(ch.mutes, mod.target);
                break;
            case "ban":
                listRemovePub(ch.members, mod.target);
                listRemovePub(ch.admins, mod.target);
                listRemovePub(ch.mutes, mod.target);
                if (!listHasPub(ch.bans, mod.target)) ch.bans.add(mod.target.toLowerCase());
                break;
            case "unban":
                listRemovePub(ch.bans, mod.target);
                break;
            case "mute":
                if (!listHasPub(ch.members, mod.target)) return null;
                if (!listHasPub(ch.mutes, mod.target)) ch.mutes.add(mod.target.toLowerCase());
                break;
            case "unmute":
                listRemovePub(ch.mutes, mod.target);
                break;
            default:
                return null;
        }
        saveChannels(list);
        if (pubEq(mod.target, me) && ("kick".equals(mod.op) || "ban".equals(mod.op))) {
            deleteChannelLocal(mod.id);
            return "removed";
        }
        return "ok";
    }

    /** Encode a CS: payload for the given channel, or "" if not syncable. */
    public String encodeChannelSync(String channelId) {
        ChannelRec c = channel(channelId);
        if (c == null) return "";
        String staff = channelStaff(c);
        return MsgCodec.encodeChanSync(c.id, staff, c.admins, c.bans, c.mutes, c.members, c.rooms);
    }

    public List<ChanInvite> pendingInvites() {
        if (!isUnlocked()) return new ArrayList<>();
        String raw = readSealed("chan_invites", "[]");
        Type t = new TypeToken<List<ChanInvite>>(){}.getType();
        List<ChanInvite> list = gson.fromJson(raw, t);
        return list == null ? new ArrayList<>() : list;
    }

    private void saveInvites(List<ChanInvite> list) {
        writeSealed("chan_invites", gson.toJson(list));
    }

    public void putInvite(ChanInvite inv) {
        requireUnlocked();
        if (inv == null || inv.id == null) return;
        if (channel(inv.id) != null) return; // already joined
        List<ChanInvite> list = pendingInvites();
        list.removeIf(x -> x != null && inv.id.equals(x.id));
        list.add(0, inv);
        if (list.size() > 50) list = new ArrayList<>(list.subList(0, 50));
        saveInvites(list);
    }

    public void removeInvite(String channelId) {
        requireUnlocked();
        List<ChanInvite> list = pendingInvites();
        list.removeIf(x -> x != null && channelId.equals(x.id));
        saveInvites(list);
    }

    /**
     * Staff only: hand ownership to another member. Caller broadcasts CM:transfer / CS.
     */
    public void transferStaff(String channelId, String newStaffPub, String actorPub) {
        requireUnlocked();
        if (newStaffPub == null || newStaffPub.length() != 64) {
            throw new IllegalArgumentException("Invalid member");
        }
        List<ChannelRec> list = channels();
        ChannelRec ch = null;
        for (ChannelRec c : list) {
            if (c != null && channelId != null && channelId.equals(c.id)) {
                ch = c;
                break;
            }
        }
        if (ch == null) throw new IllegalArgumentException("Server not found");
        if (!pubEq(channelStaff(ch), actorPub)) {
            throw new IllegalArgumentException("Only the owner can transfer ownership");
        }
        String next = newStaffPub.toLowerCase();
        if (pubEq(channelStaff(ch), next)) {
            throw new IllegalArgumentException("Already the owner");
        }
        if (!listHasPub(ch.members, next)) {
            throw new IllegalArgumentException("Not a member");
        }
        ch.staff = next;
        ch.ownerPub = next;
        listRemovePub(ch.admins, next);
        normalizeChannel(ch);
        saveChannels(list);
    }

    /**
     * Leave this server on this device. Staff must transfer ownership or delete instead.
     */
    public int leaveChannel(String categoryId, String myPub) {
        requireUnlocked();
        ChannelRec c = channel(categoryId);
        if (c != null && pubEq(channelStaff(c), myPub)) {
            throw new IllegalStateException(
                    "Transfer ownership before leaving, or delete the server");
        }
        return deleteChannelLocal(categoryId);
    }

    /**
     * Leave / delete locally: wipe messages for good, drop membership.
     * Never publishes a network delete. Callers that need network delete must broadcast first.
     */
    public int deleteChannelLocal(String categoryId) {
        requireUnlocked();
        if (!Channels.isValidId(categoryId)) return 0;
        int wiped = purgeCategoryFeed(categoryId);
        Map<String, Long> read = readCursors("channel_read");
        read.remove(categoryId);
        writeLongMap("channel_read", read);

        List<ChannelRec> list = channels();
        list.removeIf(c -> c != null && categoryId.equals(c.id));
        saveChannels(list);
        removeInvite(categoryId);

        Set<String> hidden = channelHidden();
        hidden.add(categoryId);
        writeStringSet("channels_hidden", hidden);
        return wiped;
    }

    /** Permanently remove local posts for a category and tombstone their ids. */
    public int purgeCategoryFeed(String categoryId) {
        requireUnlocked();
        String cat = Channels.isValidId(categoryId) ? categoryId : Channels.DEFAULT_ID;
        List<NostrEvent> all = feedAll();
        List<NostrEvent> keep = new ArrayList<>();
        Set<String> purged = feedPurged();
        int n = 0;
        for (NostrEvent e : all) {
            if (e != null && cat.equals(Channels.categoryOf(e))) {
                if (e.id != null) purged.add(e.id);
                n++;
            } else {
                keep.add(e);
            }
        }
        saveEvents("feed", keep);
        writeStringSet("feed_purged", purged);
        // Cap tombstones
        if (purged.size() > 2000) {
            List<String> trim = new ArrayList<>(purged);
            writeStringSet("feed_purged", new LinkedHashSet<>(trim.subList(trim.size() - 2000, trim.size())));
        }
        return n;
    }

    public boolean isFeedPurged(String rumorId) {
        if (rumorId == null || rumorId.isEmpty() || !isUnlocked()) return false;
        return feedPurged().contains(rumorId);
    }

    public boolean isChannelHidden(String id) {
        if (id == null || !isUnlocked()) return false;
        return channelHidden().contains(id);
    }

    private Set<String> feedPurged() {
        return readStringSet("feed_purged");
    }

    private Set<String> channelHidden() {
        return readStringSet("channels_hidden");
    }

    private Set<String> readStringSet(String key) {
        if (!isUnlocked()) return new LinkedHashSet<>();
        String raw = readSealed(key, "[]");
        Type t = new TypeToken<List<String>>(){}.getType();
        List<String> list = gson.fromJson(raw, t);
        return list == null ? new LinkedHashSet<>() : new LinkedHashSet<>(list);
    }

    private void writeStringSet(String key, Set<String> set) {
        writeSealed(key, gson.toJson(new ArrayList<>(set == null ? Collections.emptySet() : set)));
    }

    public List<ChatMessage> inbox() {
        if (!isUnlocked()) return new ArrayList<>();
        String raw = readSealed("inbox", "[]");
        Type t = new TypeToken<List<ChatMessage>>(){}.getType();
        List<ChatMessage> list = gson.fromJson(raw, t);
        if (list == null) return new ArrayList<>();
        // Drop leaked control frames (e.g. CS:/CM: shown before Android knew them).
        boolean dirty = false;
        List<ChatMessage> out = new ArrayList<>(list.size());
        for (ChatMessage m : list) {
            if (m != null && MsgCodec.isControl(m.text)) {
                dirty = true;
                continue;
            }
            out.add(m);
        }
        if (dirty) {
            writeSealed("inbox", gson.toJson(out));
            rebuildContactPreviews(out);
        }
        return out;
    }

    /** Recompute contact lastText/lastTs when a control frame polluted the preview. */
    private void rebuildContactPreviews(List<ChatMessage> messages) {
        List<Contact> contacts = contacts();
        if (contacts.isEmpty()) return;
        Map<String, ChatMessage> latest = new HashMap<>();
        for (ChatMessage m : messages) {
            if (m == null || m.peer == null || MsgCodec.isControl(m.text)) continue;
            ChatMessage prev = latest.get(m.peer);
            if (prev == null || m.ts >= prev.ts) latest.put(m.peer, m);
        }
        boolean touched = false;
        for (Contact c : contacts) {
            if (c == null || c.pubkey == null) continue;
            if (!MsgCodec.isControl(c.lastText)) continue;
            ChatMessage m = latest.get(c.pubkey);
            if (m != null) {
                c.lastText = m.text;
                c.lastTs = m.ts;
            } else {
                c.lastText = "";
            }
            touched = true;
        }
        if (touched) writeSealed("contacts", gson.toJson(contacts));
    }

    public void addMessage(ChatMessage m) {
        requireUnlocked();
        if (m == null || MsgCodec.isControl(m.text)) return;
        List<ChatMessage> list = inbox();
        for (ChatMessage x : list) if (m.id != null && m.id.equals(x.id)) return;
        if (m.kind == null) m.kind = "text";
        if ("out".equals(m.direction) && m.status == null) m.status = "sent";
        list.add(0, m);
        if (list.size() > 500) list = new ArrayList<>(list.subList(0, 500));
        writeSealed("inbox", gson.toJson(list));
    }

    public void updateMessage(ChatMessage patch) {
        requireUnlocked();
        if (patch == null || patch.id == null) return;
        List<ChatMessage> list = inbox();
        for (int i = 0; i < list.size(); i++) {
            ChatMessage x = list.get(i);
            if (patch.id.equals(x.id)) {
                if (patch.status != null) x.status = patch.status;
                if (patch.audioPath != null) x.audioPath = patch.audioPath;
                if (patch.text != null) x.text = patch.text;
                if (patch.kind != null) x.kind = patch.kind;
                list.set(i, x);
                writeSealed("inbox", gson.toJson(list));
                return;
            }
        }
    }

    /** Mark our outbound messages to peer as read up to ts (inclusive). */
    public int markOutboundReadUntil(String peerHex, long ts) {
        requireUnlocked();
        if (peerHex == null) return 0;
        List<ChatMessage> list = inbox();
        int n = 0;
        for (ChatMessage m : list) {
            if (!peerHex.equals(m.peer) || !"out".equals(m.direction)) continue;
            if (m.ts <= ts && !"read".equals(m.status)) {
                m.status = "read";
                n++;
            }
        }
        if (n > 0) writeSealed("inbox", gson.toJson(list));
        return n;
    }

    public long latestInboundTs(String peerHex) {
        long max = 0L;
        for (ChatMessage m : inbox()) {
            if (peerHex != null && peerHex.equals(m.peer) && "in".equals(m.direction)) {
                if (m.ts > max) max = m.ts;
            }
        }
        return max;
    }

    public long lastReadReceiptSent(String peerHex) {
        if (peerHex == null || !isUnlocked()) return 0L;
        Long v = readCursors("read_receipt_sent").get(peerHex);
        return v == null ? 0L : v;
    }

    public void setLastReadReceiptSent(String peerHex, long ts) {
        if (peerHex == null || !isUnlocked()) return;
        Map<String, Long> map = readCursors("read_receipt_sent");
        long prev = map.containsKey(peerHex) ? map.get(peerHex) : 0L;
        if (ts <= prev) return;
        map.put(peerHex, ts);
        writeLongMap("read_receipt_sent", map);
    }

    public List<Contact> contacts() {
        if (!isUnlocked()) return new ArrayList<>();
        String raw = readSealed("contacts", "[]");
        Type t = new TypeToken<List<Contact>>(){}.getType();
        List<Contact> list = gson.fromJson(raw, t);
        if (list == null) list = new ArrayList<>();
        Collections.sort(list, (a, b) -> Long.compare(
                Math.max(b.lastTs, b.addedAt), Math.max(a.lastTs, a.addedAt)));
        return list;
    }

    public void upsertContact(Contact c) {
        requireUnlocked();
        if (c == null || c.pubkey == null) return;
        c.pubkey = c.pubkey.trim().toLowerCase();
        if (c.pubkey.length() != 64) return;
        if (MsgCodec.isControl(c.lastText)) c.lastText = "";
        List<Contact> list = contacts();
        boolean found = false;
        for (int i = 0; i < list.size(); i++) {
            String pk = list.get(i).pubkey == null ? "" : list.get(i).pubkey.trim().toLowerCase();
            if (pk.equals(c.pubkey)) {
                Contact old = list.get(i);
                if (c.npub == null) c.npub = old.npub;
                if (c.label == null) c.label = old.label;
                if (c.addedAt == 0) c.addedAt = old.addedAt;
                if (c.lastText == null) c.lastText = old.lastText;
                if (c.lastTs == 0) c.lastTs = old.lastTs;
                if (c.relayUrl == null) c.relayUrl = old.relayUrl;
                list.set(i, c);
                found = true;
                break;
            }
        }
        if (!found) {
            if (c.addedAt == 0) c.addedAt = System.currentTimeMillis();
            list.add(c);
        }
        writeSealed("contacts", gson.toJson(list));
    }

    public List<NostrEvent> outbox() {
        return loadEvents("outbox");
    }

    public void pushOutbox(NostrEvent e) {
        requireUnlocked();
        if (e == null) return;
        // Only persist private wraps + profile metadata. Never legacy kind 1/4.
        if (e.kind != GiftWrap.KIND_WRAP && e.kind != 0) return;
        List<NostrEvent> list = outbox();
        for (NostrEvent x : list) if (e.id.equals(x.id)) return;
        list.add(0, e);
        if (list.size() > 200) list = new ArrayList<>(list.subList(0, 200));
        saveEvents("outbox", list);
    }

    public void clearAll() {
        lock();
        prefs.edit().clear().apply();
    }

    public String getDisplayName() {
        if (!isUnlocked()) return "";
        String n = readSealed("display_name", "");
        return n == null ? "" : n.trim();
    }

    public void setDisplayName(String name) {
        requireUnlocked();
        String n = name == null ? "" : name.trim();
        if (n.length() > 40) n = n.substring(0, 40);
        writeSealed("display_name", n);
    }

    public byte[] getAvatarBytes() {
        if (!isUnlocked()) return null;
        String b64 = readSealed("avatar_b64", "");
        if (b64 == null || b64.isEmpty()) return null;
        try {
            return Base64.decode(b64, Base64.NO_WRAP);
        } catch (Exception e) {
            return null;
        }
    }

    public void setAvatarBytes(byte[] jpegOrPng) {
        requireUnlocked();
        if (jpegOrPng == null || jpegOrPng.length == 0) {
            clearAvatar();
            return;
        }
        writeSealed("avatar_b64", Base64.encodeToString(jpegOrPng, Base64.NO_WRAP));
    }

    public void clearAvatar() {
        requireUnlocked();
        writeSealed("avatar_b64", "");
    }

    public boolean hasCustomAvatar() {
        byte[] b = getAvatarBytes();
        return b != null && b.length > 0;
    }

    /** Keep in step with the desktop AVATAR_PX so both platforms send the same size. */
    private static final int SHARE_AVATAR_PX = 128;

    /**
     * Our picture shrunk for the wire. The stored copy is 256px for our own screen, but
     * the card rides inside a DM, so contacts get a smaller one. "" when none is set.
     */
    public String shareableAvatarB64() {
        byte[] raw = getAvatarBytes();
        if (raw == null || raw.length == 0) return "";
        android.graphics.Bitmap b = android.graphics.BitmapFactory.decodeByteArray(raw, 0, raw.length);
        if (b == null) return "";
        android.graphics.Bitmap small =
                android.graphics.Bitmap.createScaledBitmap(b, SHARE_AVATAR_PX, SHARE_AVATAR_PX, true);
        try {
            for (int q : new int[]{82, 70, 60, 45}) {
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                small.compress(android.graphics.Bitmap.CompressFormat.JPEG, q, bos);
                byte[] out = bos.toByteArray();
                if (out.length <= MsgCodec.MAX_AVATAR_BYTES) {
                    return Base64.encodeToString(out, Base64.NO_WRAP);
                }
            }
            return "";
        } finally {
            if (small != b) small.recycle();
        }
    }

    /** Cached display names from kind-0 profiles (pubkey hex -> name). */
    public Map<String, String> peerNames() {
        if (!isUnlocked()) return new HashMap<>();
        String raw = readSealed("peer_names", "{}");
        Map<String, String> out = new HashMap<>();
        try {
            JSONObject o = new JSONObject(raw);
            Iterator<String> keys = o.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                out.put(k, o.optString(k, ""));
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    public void putPeerName(String pubkeyHex, String name) {
        if (pubkeyHex == null || name == null) return;
        String n = name.trim();
        if (n.isEmpty()) return;
        Map<String, String> map = peerNames();
        map.put(pubkeyHex, n.length() > 40 ? n.substring(0, 40) : n);
        try {
            writeSealed("peer_names", new JSONObject(map).toString());
        } catch (Exception ignored) {
        }
    }

    public String peerName(String pubkeyHex) {
        if (pubkeyHex == null) return "";
        String n = peerNames().get(pubkeyHex);
        return n == null ? "" : n;
    }

    /** Profile pictures contacts sent us over the encrypted channel (pubkey hex -> base64 JPEG). */
    public Map<String, String> peerAvatars() {
        if (!isUnlocked()) return new HashMap<>();
        String raw = readSealed("peer_avatars", "{}");
        Map<String, String> out = new HashMap<>();
        try {
            JSONObject o = new JSONObject(raw);
            Iterator<String> keys = o.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                out.put(k, o.optString(k, ""));
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    /** An empty or null value drops the picture, so a peer can take theirs back down. */
    public void putPeerAvatar(String pubkeyHex, String b64) {
        if (pubkeyHex == null) return;
        Map<String, String> map = peerAvatars();
        if (b64 == null || b64.isEmpty()) map.remove(pubkeyHex);
        else map.put(pubkeyHex, b64);
        try {
            writeSealed("peer_avatars", new JSONObject(map).toString());
        } catch (Exception ignored) {
        }
    }

    public String peerAvatar(String pubkeyHex) {
        if (pubkeyHex == null) return "";
        String b = peerAvatars().get(pubkeyHex);
        return b == null ? "" : b;
    }

    /** Mark DM thread as read up to now (or given ts). */
    public void markPeerRead(String peerHex) {
        markPeerRead(peerHex, System.currentTimeMillis());
    }

    public void markPeerRead(String peerHex, long ts) {
        if (peerHex == null || !isUnlocked()) return;
        Map<String, Long> map = readCursors("dm_read");
        long prev = map.containsKey(peerHex) ? map.get(peerHex) : 0L;
        if (ts <= prev) return;
        map.put(peerHex, ts);
        writeLongMap("dm_read", map);
    }

    public long peerReadAt(String peerHex) {
        if (peerHex == null || !isUnlocked()) return 0L;
        Long v = readCursors("dm_read").get(peerHex);
        return v == null ? 0L : v;
    }

    public int unreadDmCount(String peerHex) {
        if (peerHex == null || !isUnlocked()) return 0;
        long readAt = peerReadAt(peerHex);
        int n = 0;
        for (ChatMessage m : inbox()) {
            if (peerHex.equals(m.peer) && "in".equals(m.direction) && m.ts > readAt) n++;
        }
        return n;
    }

    public int totalUnreadDms() {
        if (!isUnlocked()) return 0;
        Map<String, Long> reads = readCursors("dm_read");
        Map<String, Integer> counts = new HashMap<>();
        for (ChatMessage m : inbox()) {
            if (!"in".equals(m.direction) || m.peer == null) continue;
            long readAt = reads.containsKey(m.peer) ? reads.get(m.peer) : 0L;
            if (m.ts > readAt) {
                Integer c = counts.get(m.peer);
                counts.put(m.peer, c == null ? 1 : c + 1);
            }
        }
        int total = 0;
        for (int c : counts.values()) total += c;
        return total;
    }

    public void markChannelRead(String categoryId) {
        if (categoryId == null || !isUnlocked()) return;
        Map<String, Long> map = readCursors("channel_read");
        map.put(categoryId, System.currentTimeMillis());
        writeLongMap("channel_read", map);
    }

    public boolean channelHasUnread(String categoryId) {
        if (categoryId == null || !isUnlocked()) return false;
        NostrEvent latest = latestInCategory(categoryId);
        if (latest == null) return false;
        Long readAt = readCursors("channel_read").get(categoryId);
        long ts = latest.createdAt * 1000L;
        return readAt == null || ts > readAt;
    }

    public long channelReadAt(String categoryId) {
        if (categoryId == null || !isUnlocked()) return 0L;
        Long v = readCursors("channel_read").get(categoryId);
        return v == null ? 0L : v;
    }

    private Map<String, Long> readCursors(String key) {
        Map<String, Long> out = new HashMap<>();
        if (!isUnlocked()) return out;
        try {
            JSONObject o = new JSONObject(readSealed(key, "{}"));
            Iterator<String> keys = o.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                out.put(k, o.optLong(k, 0L));
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    private void writeLongMap(String key, Map<String, Long> map) {
        try {
            JSONObject o = new JSONObject();
            for (Map.Entry<String, Long> e : map.entrySet()) {
                o.put(e.getKey(), e.getValue());
            }
            writeSealed(key, o.toString());
        } catch (Exception ignored) {
        }
    }

    private void requireUnlocked() {
        if (!isUnlocked()) throw new IllegalStateException("Vault locked");
    }

    private List<NostrEvent> loadEvents(String key) {
        if (!isUnlocked()) return new ArrayList<>();
        String raw = readSealed(key, "[]");
        List<NostrEvent> list = new ArrayList<>();
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                list.add(NostrEvent.fromJson(arr.getJSONObject(i)));
            }
        } catch (Exception ignored) {
        }
        return list;
    }

    private void saveEvents(String key, List<NostrEvent> list) {
        try {
            JSONArray arr = new JSONArray();
            for (NostrEvent e : list) arr.put(e.toJson());
            writeSealed(key, arr.toString());
        } catch (Exception ex) {
            writeSealed(key, "[]");
        }
    }

    private String readPlain(String key, String def) {
        return prefs.getString(key, def);
    }

    private String readSealed(String key, String defPlain) {
        requireUnlocked();
        String sealed = prefs.getString("enc_" + sk(key), null);
        if (sealed == null) return defPlain;
        try {
            return AesGcm.decrypt(sessionKey, sealed);
        } catch (Exception e) {
            return defPlain;
        }
    }

    private void writeSealed(String key, String plain) {
        requireUnlocked();
        try {
            prefs.edit().putString("enc_" + sk(key), AesGcm.encrypt(sessionKey, plain)).apply();
        } catch (Exception e) {
            throw new IllegalStateException("Chiffrement cache impossible", e);
        }
    }

    private String readSealedGlobal(String key, String defPlain) {
        requireUnlocked();
        String sealed = prefs.getString("enc_global_" + key, null);
        if (sealed == null) return defPlain;
        try {
            return AesGcm.decrypt(sessionKey, sealed);
        } catch (Exception e) {
            return defPlain;
        }
    }

    private void writeSealedGlobal(String key, String plain) {
        requireUnlocked();
        try {
            prefs.edit().putString("enc_global_" + key, AesGcm.encrypt(sessionKey, plain)).apply();
        } catch (Exception e) {
            throw new IllegalStateException("Chiffrement cache impossible", e);
        }
    }

}
