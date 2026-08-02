package com.sec.vault.data;

import android.content.Context;
import android.content.SharedPreferences;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import com.sec.vault.crypto.AesGcm;
import com.sec.vault.nostr.Channels;
import com.sec.vault.nostr.GiftWrap;
import com.sec.vault.nostr.NostrEvent;

import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Sensitive cache is sealed with the vault data-key.
 * While locked (no session key), reads return empty — ciphertext stays undecryptable.
 */
public final class LocalStore {
    /** Minimal default set — less IP fan-out. User can edit. */
    public static final String[] DEFAULT_RELAYS = new String[]{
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
    }

    public static class ChatMessage {
        public String id;
        public String peer;
        public String text;
        public long ts;
        public String direction;
        /** text | voice | (null → text) */
        public String kind;
        /** sent | read — outbound delivery/read markers */
        public String status;
        /** Absolute path to local AAC for voice notes */
        public String audioPath;
    }

    /** Private channel — join by invite only. */
    public static class ChannelRec {
        public String id;
        public String title;
        public long addedAt;
        /** Hex pubkeys of accepted members (includes self). */
        public List<String> members = new ArrayList<>();
        public String ownerPub;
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
        String saved = prefs.getString("active_ns", "");
        ns = saved == null ? "" : saved;
    }

    public void unlock(byte[] dataKey) {
        sessionKey = dataKey;
    }

    public void lock() {
        AesGcm.wipe(sessionKey);
        sessionKey = null;
    }

    /** Scope sealed data per identity (disposable circles). */
    public void bindIdentity(String pubHex) {
        String next = pubHex == null ? "" : pubHex.toLowerCase();
        if (next.equals(ns)) return;
        if (ns.isEmpty() && !next.isEmpty() && !prefs.getBoolean("ns_migrated", false)) {
            migrateLegacyNamespace(next);
        }
        ns = next;
        prefs.edit().putString("active_ns", ns).apply();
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
        String raw = readPlain("relays_plain", null);
        if (raw != null && !raw.isEmpty()) {
            List<String> saved = gson.fromJson(raw, new TypeToken<List<String>>(){}.getType());
            if (saved != null && !saved.isEmpty()) {
                List<String> out = new ArrayList<>();
                for (String r : saved) {
                    if (r != null) {
                        String t = r.trim();
                        if (!t.isEmpty() && !out.contains(t)) out.add(t);
                    }
                }
                if (!out.isEmpty()) return out;
            }
        }
        List<String> out = new ArrayList<>();
        for (String r : DEFAULT_RELAYS) out.add(r);
        return out;
    }

    public void setRelays(List<String> list) {
        List<String> clean = new ArrayList<>();
        if (list != null) {
            for (String r : list) {
                if (r == null) continue;
                String t = r.trim();
                if (!t.isEmpty() && !clean.contains(t)) clean.add(t);
            }
        }
        prefs.edit().putString("relays_plain", gson.toJson(clean)).apply();
    }

    public boolean isTorEnabled() {
        return prefs.getBoolean("tor_enabled", false);
    }

    public void setTorEnabled(boolean on) {
        prefs.edit().putBoolean("tor_enabled", on).apply();
    }

    public boolean isTorOnly() {
        return prefs.getBoolean("tor_only", false);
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

    /** Orbot HTTP CONNECT port — preferred for OkHttp WSS. */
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

    /** Auto-lock delay while in background (seconds). 0 = immediate on stop. */
    public int autoLockSeconds() {
        return prefs.getInt("autolock_sec", 60);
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

    public NostrEvent latestInCategory(String categoryId) {
        List<NostrEvent> list = feed(categoryId);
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
            if (c.members == null) c.members = new ArrayList<>();
        }
        return list;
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

    /** Legacy custom channels had no members list — treat owner/self as member. */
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
        if (name.isEmpty()) throw new IllegalArgumentException("Nom requis");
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
        rec.members = new ArrayList<>();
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
        if (!Channels.isValidId(id)) throw new IllegalArgumentException("Canal invalide");
        Set<String> hidden = channelHidden();
        hidden.remove(id);
        writeStringSet("channels_hidden", hidden);

        List<ChannelRec> list = channels();
        for (ChannelRec c : list) {
            if (c != null && id.equals(c.id)) {
                ensureMember(c, myPub);
                ensureMember(c, inviterPub);
                if (title != null && !title.trim().isEmpty()) c.title = title.trim();
                saveChannels(list);
                return c;
            }
        }
        ChannelRec rec = new ChannelRec();
        rec.id = id;
        rec.title = (title != null && !title.trim().isEmpty()) ? title.trim() : id;
        rec.addedAt = System.currentTimeMillis();
        rec.ownerPub = inviterPub == null ? "" : inviterPub.toLowerCase();
        rec.members = new ArrayList<>();
        ensureMember(rec, myPub);
        ensureMember(rec, inviterPub);
        list.add(0, rec);
        saveChannels(list);
        return rec;
    }

    /** Inviter side: peer accepted — add to members so future posts reach them. */
    public void addChannelMember(String channelId, String peerPub) {
        requireUnlocked();
        List<ChannelRec> list = channels();
        for (ChannelRec c : list) {
            if (c != null && channelId.equals(c.id)) {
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
     * Leave / delete locally: wipe messages for good, drop membership.
     * Never publishes a network delete.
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
        return list == null ? new ArrayList<>() : list;
    }

    public void addMessage(ChatMessage m) {
        requireUnlocked();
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
        // Only persist private wraps + profile metadata — never legacy kind 1/4.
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
        if (!isUnlocked()) throw new IllegalStateException("Coffre verrouillé");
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
