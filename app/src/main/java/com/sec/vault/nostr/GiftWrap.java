package com.sec.vault.nostr;

import org.json.JSONArray;
import org.json.JSONObject;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * NIP-59 gift wrap + NIP-17 private DMs.
 * Outer event kind 1059 is signed by an ephemeral key. Sender identity stays in the seal.
 */
public final class GiftWrap {
    public static final int KIND_SEAL = 13;
    public static final int KIND_DM = 14;
    public static final int KIND_ANNOUNCE = 1;
    public static final int KIND_WRAP = 1059;

    private static final long TWO_DAYS = 2L * 24 * 60 * 60;

    private GiftWrap() {}

    public static final class Bundle {
        public final NostrEvent rumor;
        public final List<NostrEvent> wraps;

        public Bundle(NostrEvent rumor, List<NostrEvent> wraps) {
            this.rumor = rumor;
            this.wraps = wraps;
        }
    }

    /** Private channel announcement. One rumor, gift-wrapped to self + recipients. */
    public static Bundle wrapAnnouncement(byte[] senderPriv, String content, String categoryId,
                                          List<String> recipientPubHex) throws Exception {
        return wrapAnnouncement(senderPriv, content, categoryId, null, null, null, recipientPubHex);
    }

    public static Bundle wrapAnnouncement(byte[] senderPriv, String content, String categoryId,
                                          String channelName, List<String> recipientPubHex)
            throws Exception {
        return wrapAnnouncement(senderPriv, content, categoryId, channelName, null, null,
                recipientPubHex);
    }

    public static Bundle wrapAnnouncement(byte[] senderPriv, String content, String categoryId,
                                          String channelName, String roomId, String roomTitle,
                                          List<String> recipientPubHex) throws Exception {
        String cat = Channels.isValidId(categoryId) ? categoryId : Channels.DEFAULT_ID;
        NostrEvent rumor = createRumor(senderPriv, KIND_ANNOUNCE, content,
                catTags(cat, channelName, roomId, roomTitle));
        List<String> targets = targets(senderPriv, recipientPubHex);
        List<NostrEvent> wraps = new ArrayList<>();
        for (String pk : targets) {
            wraps.add(wrapRumor(rumor, senderPriv, pk));
        }
        return new Bundle(rumor, wraps);
    }

    /**
     * NIP-17 DM: wraps for sender (self-copy) + recipient.
     * Optional relay hint on {@code p} tag for private/self-hosted delivery.
     */
    public static List<NostrEvent> wrapDm(byte[] senderPriv, String recipientPubHex, String message)
            throws Exception {
        return wrapDm(senderPriv, recipientPubHex, message, null);
    }

    public static List<NostrEvent> wrapDm(byte[] senderPriv, String recipientPubHex, String message,
                                          String relayHint) throws Exception {
        String senderPub = Hex.encode(NostrCrypto.pubKeyXOnly(senderPriv));
        String peer = recipientPubHex == null ? "" : recipientPubHex.trim().toLowerCase();
        List<NostrEvent> out = new ArrayList<>();
        // Recipient wrap FIRST so desktop/phone get the delivery even if the
        // process is killed during anti-correlation jitter of the self-copy.
        out.add(wrapDmTo(senderPriv, peer, peer, message, relayHint));
        out.add(wrapDmTo(senderPriv, senderPub, peer, message, relayHint));
        return out;
    }

    private static NostrEvent wrapDmTo(byte[] senderPriv, String wrapToPub, String peerTagged,
                                       String message, String relayHint) throws Exception {
        String to = wrapToPub == null ? "" : wrapToPub.trim().toLowerCase();
        String tagged = peerTagged == null ? "" : peerTagged.trim().toLowerCase();
        List<List<String>> tags = new ArrayList<>();
        List<String> p = new ArrayList<>();
        p.add("p");
        p.add(tagged);
        if (relayHint != null && !relayHint.trim().isEmpty()) p.add(relayHint.trim());
        tags.add(p);
        NostrEvent rumor = createRumor(senderPriv, KIND_DM, message, tags);
        return wrapRumor(rumor, senderPriv, to);
    }

    public static NostrEvent unwrap(byte[] recipientPriv, NostrEvent wrap) throws Exception {
        if (wrap.kind != KIND_WRAP) throw new IllegalArgumentException("not wrap");
        // seal
        String sealJson = Nip44.decryptFrom(recipientPriv, Hex.decode(wrap.pubkey), wrap.content);
        NostrEvent seal = rumorFromJson(new JSONObject(sealJson));
        if (seal.kind != KIND_SEAL) throw new IllegalArgumentException("not seal");
        if (!seal.verifySignature()) throw new IllegalArgumentException("bad seal");
        // rumor
        String rumorJson = Nip44.decryptFrom(recipientPriv, Hex.decode(seal.pubkey), seal.content);
        NostrEvent rumor = rumorFromJson(new JSONObject(rumorJson));
        // NIP-59: the seal author is the only authenticated sender. Without this
        // check any sender can set an arbitrary rumor pubkey and impersonate them.
        if (seal.pubkey == null || rumor.pubkey == null
                || !seal.pubkey.equalsIgnoreCase(rumor.pubkey)) {
            throw new IllegalArgumentException("seal/rumor sender mismatch");
        }
        return rumor;
    }

    public static NostrEvent wrapRumor(NostrEvent rumor, byte[] senderPriv, String recipientPubHex)
            throws Exception {
        NostrEvent seal = createSeal(rumor, senderPriv, recipientPubHex);
        return createWrap(seal, recipientPubHex);
    }

    public static NostrEvent createRumor(byte[] priv, int kind, String content,
                                         List<List<String>> tags) throws Exception {
        NostrEvent e = new NostrEvent();
        e.pubkey = Hex.encode(NostrCrypto.pubKeyXOnly(priv));
        e.createdAt = System.currentTimeMillis() / 1000L;
        e.kind = kind;
        e.content = content == null ? "" : content;
        e.tags = tags == null ? new ArrayList<>() : tags;
        e.sig = "";
        String serialized = NostrEvent.serializeForId(e);
        e.id = Hex.encode(NostrCrypto.sha256(serialized.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        return e;
    }

    public static NostrEvent createSeal(NostrEvent rumor, byte[] senderPriv, String recipientPubHex)
            throws Exception {
        NostrEvent seal = new NostrEvent();
        seal.pubkey = Hex.encode(NostrCrypto.pubKeyXOnly(senderPriv));
        seal.createdAt = randomNow();
        seal.kind = KIND_SEAL;
        seal.tags = new ArrayList<>();
        seal.content = Nip44.encryptFor(senderPriv, Hex.decode(recipientPubHex), rumorToJson(rumor).toString());
        finalizeSigned(seal, senderPriv);
        return seal;
    }

    public static NostrEvent createWrap(NostrEvent seal, String recipientPubHex) throws Exception {
        byte[] rnd = NostrCrypto.generatePrivKey();
        try {
            String to = recipientPubHex == null ? "" : recipientPubHex.trim().toLowerCase();
            NostrEvent wrap = new NostrEvent();
            wrap.pubkey = Hex.encode(NostrCrypto.pubKeyXOnly(rnd));
            wrap.createdAt = randomNow();
            wrap.kind = KIND_WRAP;
            List<String> p = new ArrayList<>();
            p.add("p");
            p.add(to);
            wrap.tags = new ArrayList<>();
            wrap.tags.add(p);
            wrap.content = Nip44.encryptFor(rnd, Hex.decode(to), rumorToJson(seal).toString());
            finalizeSigned(wrap, rnd);
            return wrap;
        } finally {
            java.util.Arrays.fill(rnd, (byte) 0);
        }
    }

    private static List<List<String>> catTags(String categoryId, String channelName,
                                              String roomId, String roomTitle) {
        List<List<String>> tags = new ArrayList<>();
        List<String> t = new ArrayList<>();
        t.add("t");
        t.add(Channels.tagFor(categoryId));
        tags.add(t);
        if (channelName != null && !channelName.trim().isEmpty()) {
            List<String> cn = new ArrayList<>();
            cn.add("cn");
            String name = channelName.trim();
            if (name.length() > 64) name = name.substring(0, 64);
            cn.add(name);
            tags.add(cn);
        }
        String rid = roomId == null ? "" : roomId.trim();
        if (rid.length() > 32) rid = rid.substring(0, 32);
        if (!Channels.isValidId(rid)) rid = Channels.DEFAULT_ID;
        List<String> rn = new ArrayList<>();
        rn.add("rn");
        rn.add(rid);
        tags.add(rn);
        String rt = roomTitle == null || roomTitle.trim().isEmpty() ? rid : roomTitle.trim();
        if (rt.length() > 64) rt = rt.substring(0, 64);
        List<String> rtTag = new ArrayList<>();
        rtTag.add("rt");
        rtTag.add(rt);
        tags.add(rtTag);
        return tags;
    }

    private static List<String> targets(byte[] senderPriv, List<String> recipients) {
        LinkedHashSet<String> set = new LinkedHashSet<>();
        set.add(Hex.encode(NostrCrypto.pubKeyXOnly(senderPriv)));
        if (recipients != null) {
            for (String r : recipients) {
                if (r != null && r.length() == 64) set.add(r.toLowerCase());
            }
        }
        return new ArrayList<>(set);
    }

    private static long randomNow() {
        long now = System.currentTimeMillis() / 1000L;
        long skew = (long) (new SecureRandom().nextDouble() * TWO_DAYS);
        return now - skew;
    }

    private static void finalizeSigned(NostrEvent e, byte[] priv) throws Exception {
        String serialized = NostrEvent.serializeForId(e);
        byte[] hash = NostrCrypto.sha256(serialized.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        e.id = Hex.encode(hash);
        e.sig = Hex.encode(NostrCrypto.signSchnorr(hash, priv));
    }

    static JSONObject rumorToJson(NostrEvent e) throws Exception {
        JSONObject o = new JSONObject();
        o.put("id", e.id);
        o.put("pubkey", e.pubkey);
        o.put("created_at", e.createdAt);
        o.put("kind", e.kind);
        JSONArray tags = new JSONArray();
        for (List<String> tag : e.tags) {
            JSONArray a = new JSONArray();
            for (String s : tag) a.put(s);
            tags.put(a);
        }
        o.put("tags", tags);
        o.put("content", e.content);
        o.put("sig", e.sig == null ? "" : e.sig);
        return o;
    }

    static NostrEvent rumorFromJson(JSONObject o) throws Exception {
        NostrEvent e = new NostrEvent();
        e.id = o.optString("id", "");
        e.pubkey = o.getString("pubkey");
        e.createdAt = o.getLong("created_at");
        e.kind = o.getInt("kind");
        e.content = o.optString("content", "");
        e.sig = o.optString("sig", "");
        e.tags = new ArrayList<>();
        JSONArray tags = o.optJSONArray("tags");
        if (tags != null) {
            for (int i = 0; i < tags.length(); i++) {
                JSONArray a = tags.getJSONArray(i);
                List<String> tag = new ArrayList<>();
                for (int j = 0; j < a.length(); j++) tag.add(a.getString(j));
                e.tags.add(tag);
            }
        }
        if (e.id == null || e.id.isEmpty()) {
            e.id = Hex.encode(NostrCrypto.sha256(
                    NostrEvent.serializeForId(e).getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        }
        return e;
    }
}
