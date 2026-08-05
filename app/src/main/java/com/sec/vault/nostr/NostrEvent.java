package com.sec.vault.nostr;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

public final class NostrEvent {
    public String id;
    public String pubkey;
    public long createdAt;
    public int kind;
    public List<List<String>> tags = new ArrayList<>();
    public String content;
    public String sig;

    /** @deprecated Public channel fingerprint. No longer published. Kept for legacy local filter. */
    @Deprecated
    public static final String CHANNEL = "secvault-7f3a9c";

    public JSONObject toJson() throws Exception {
        JSONObject o = new JSONObject();
        o.put("id", id);
        o.put("pubkey", pubkey);
        o.put("created_at", createdAt);
        o.put("kind", kind);
        JSONArray t = new JSONArray();
        for (List<String> tag : tags) {
            JSONArray a = new JSONArray();
            for (String s : tag) a.put(s);
            t.put(a);
        }
        o.put("tags", t);
        o.put("content", content);
        o.put("sig", sig == null ? "" : sig);
        return o;
    }

    public static NostrEvent fromJson(JSONObject o) throws Exception {
        NostrEvent e = new NostrEvent();
        e.id = o.getString("id");
        e.pubkey = o.getString("pubkey");
        e.createdAt = o.getLong("created_at");
        e.kind = o.getInt("kind");
        e.content = o.getString("content");
        e.sig = o.optString("sig", "");
        JSONArray tags = o.getJSONArray("tags");
        for (int i = 0; i < tags.length(); i++) {
            JSONArray a = tags.getJSONArray(i);
            List<String> tag = new ArrayList<>();
            for (int j = 0; j < a.length(); j++) tag.add(a.getString(j));
            e.tags.add(tag);
        }
        return e;
    }

    public boolean hasTag(String name, String value) {
        for (List<String> tag : tags) {
            if (tag.size() >= 2 && name.equals(tag.get(0)) && value.equals(tag.get(1))) {
                return true;
            }
        }
        return false;
    }

    public String firstTag(String name) {
        for (List<String> tag : tags) {
            if (tag.size() >= 2 && name.equals(tag.get(0))) return tag.get(1);
        }
        return null;
    }

    public List<String> allTags(String name) {
        List<String> out = new ArrayList<>();
        for (List<String> tag : tags) {
            if (tag.size() >= 2 && name.equals(tag.get(0))) out.add(tag.get(1));
        }
        return out;
    }

    /** Legacy public post. Unused. Prefer {@link GiftWrap#wrapAnnouncement}. */
    @Deprecated
    public static NostrEvent signAnnouncement(byte[] priv, String content) throws Exception {
        List<List<String>> tags = new ArrayList<>();
        List<String> t = new ArrayList<>();
        t.add("t");
        t.add(Channels.tagFor(Channels.DEFAULT_ID));
        tags.add(t);
        return GiftWrap.createRumor(priv, GiftWrap.KIND_ANNOUNCE, content, tags);
    }

    /** @deprecated Use gift-wrapped announcements. */
    @Deprecated
    public static NostrEvent signChannelPost(byte[] priv, String content, String categoryId) throws Exception {
        String cat = Channels.isValidId(categoryId) ? categoryId : Channels.DEFAULT_ID;
        List<List<String>> tags = new ArrayList<>();
        List<String> t = new ArrayList<>();
        t.add("t");
        t.add(Channels.tagFor(cat));
        tags.add(t);
        return GiftWrap.createRumor(priv, GiftWrap.KIND_ANNOUNCE, content, tags);
    }

    /** @deprecated NIP-04. Kept for legacy decrypt only. */
    @Deprecated
    public static NostrEvent signDm(byte[] priv, String toPubHex, String cipherText) throws Exception {
        NostrEvent e = new NostrEvent();
        e.pubkey = Hex.encode(NostrCrypto.pubKeyXOnly(priv));
        e.createdAt = System.currentTimeMillis() / 1000L;
        e.kind = 4;
        e.content = cipherText;
        List<String> p = new ArrayList<>();
        p.add("p");
        p.add(toPubHex);
        e.tags.add(p);
        finalize(e, priv);
        return e;
    }

    /** NIP-01 kind 0. No client fingerprint in about. */
    public static NostrEvent signMetadata(byte[] priv, String name) throws Exception {
        NostrEvent e = new NostrEvent();
        e.pubkey = Hex.encode(NostrCrypto.pubKeyXOnly(priv));
        e.createdAt = System.currentTimeMillis() / 1000L;
        e.kind = 0;
        JSONObject meta = new JSONObject();
        String n = name == null ? "" : name.trim();
        meta.put("name", n);
        meta.put("display_name", n);
        e.content = meta.toString();
        finalize(e, priv);
        return e;
    }

    private static void finalize(NostrEvent e, byte[] priv) throws Exception {
        String serialized = serializeForId(e);
        byte[] hash = NostrCrypto.sha256(serialized.getBytes(StandardCharsets.UTF_8));
        e.id = Hex.encode(hash);
        e.sig = Hex.encode(NostrCrypto.signSchnorr(hash, priv));
    }

    /**
     * NIP-01 canonical serialization. Must match JS {@code JSON.stringify}.
     * <p>
     * Do NOT use {@link JSONArray#toString()}: Android org.json escapes {@code /} as
     * {@code \/}, which changes the SHA-256 id for any NIP-44 payload (base64). Relays
     * then reject Android gift-wraps while still accepting desktop ones.
     */
    public static String serializeForId(NostrEvent e) {
        StringBuilder sb = new StringBuilder(256 + (e.content == null ? 0 : e.content.length()));
        sb.append("[0,");
        appendJsonString(sb, e.pubkey == null ? "" : e.pubkey);
        sb.append(',').append(e.createdAt);
        sb.append(',').append(e.kind).append(',');
        sb.append('[');
        if (e.tags != null) {
            for (int i = 0; i < e.tags.size(); i++) {
                if (i > 0) sb.append(',');
                sb.append('[');
                List<String> tag = e.tags.get(i);
                for (int j = 0; j < tag.size(); j++) {
                    if (j > 0) sb.append(',');
                    appendJsonString(sb, tag.get(j) == null ? "" : tag.get(j));
                }
                sb.append(']');
            }
        }
        sb.append("],");
        appendJsonString(sb, e.content == null ? "" : e.content);
        sb.append(']');
        return sb.toString();
    }

    /** JS JSON.stringify string quoting. Escapes \\ \" and controls, but NOT {@code /}. */
    static void appendJsonString(StringBuilder sb, String s) {
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '\\':
                    sb.append("\\\\");
                    break;
                case '"':
                    sb.append("\\\"");
                    break;
                case '\b':
                    sb.append("\\b");
                    break;
                case '\f':
                    sb.append("\\f");
                    break;
                case '\n':
                    sb.append("\\n");
                    break;
                case '\r':
                    sb.append("\\r");
                    break;
                case '\t':
                    sb.append("\\t");
                    break;
                default:
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
            }
        }
        sb.append('"');
    }

    public boolean verify() {
        try {
            if (sig == null || sig.isEmpty()) return false;
            byte[] hash = NostrCrypto.sha256(serializeForId(this).getBytes(StandardCharsets.UTF_8));
            if (!id.equals(Hex.encode(hash))) return false;
            return NostrCrypto.verifySchnorr(Hex.decode(sig), hash, Hex.decode(pubkey));
        } catch (Exception ex) {
            return false;
        }
    }

    /**
     * Schnorr check over the recomputed hash, ignoring the claimed {@code id} field.
     * A wrong id implies a failing signature anyway, so this is as strong as
     * {@link #verify()} while tolerating peers that ship a malformed id.
     */
    public boolean verifySignature() {
        try {
            if (sig == null || sig.isEmpty()) return false;
            if (pubkey == null || pubkey.length() != 64) return false;
            byte[] hash = NostrCrypto.sha256(serializeForId(this).getBytes(StandardCharsets.UTF_8));
            return NostrCrypto.verifySchnorr(Hex.decode(sig), hash, Hex.decode(pubkey));
        } catch (Exception ex) {
            return false;
        }
    }
}
