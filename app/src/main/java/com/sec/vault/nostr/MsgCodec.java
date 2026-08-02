package com.sec.vault.nostr;

/**
 * Compact SEC control / media payloads inside NIP-17 content.
 * Keep control frames tiny for Bluetooth P2P; voice is internet-only.
 */
public final class MsgCodec {
    public static final String PREFIX_READ = "\u0001R:";
    public static final String PREFIX_VOICE = "\u0001V:";
    /** Channel invite: \u0001CI:id\\ntitle */
    public static final String PREFIX_CHAN_INVITE = "\u0001CI:";
    /** Channel accept: \u0001CA:id */
    public static final String PREFIX_CHAN_ACCEPT = "\u0001CA:";
    /** Channel decline: \u0001CD:id */
    public static final String PREFIX_CHAN_DECLINE = "\u0001CD:";

    /** Max raw audio bytes (~12s AAC Lo) — under NIP-44 plaintext limit. */
    public static final int MAX_VOICE_BYTES = 36_000;
    /** Max recording duration. */
    public static final int MAX_VOICE_MS = 12_000;

    private MsgCodec() {}

    public static String encodeRead(long readUntilTs) {
        return PREFIX_READ + readUntilTs;
    }

    public static Long parseRead(String content) {
        if (content == null || !content.startsWith(PREFIX_READ)) return null;
        try {
            return Long.parseLong(content.substring(PREFIX_READ.length()).trim());
        } catch (Exception e) {
            return null;
        }
    }

    public static String encodeVoice(byte[] aacBytes) {
        return PREFIX_VOICE + android.util.Base64.encodeToString(aacBytes, android.util.Base64.NO_WRAP);
    }

    public static byte[] parseVoice(String content) {
        if (content == null || !content.startsWith(PREFIX_VOICE)) return null;
        try {
            byte[] raw = android.util.Base64.decode(
                    content.substring(PREFIX_VOICE.length()), android.util.Base64.NO_WRAP);
            if (raw.length == 0 || raw.length > MAX_VOICE_BYTES + 4096) return null;
            return raw;
        } catch (Exception e) {
            return null;
        }
    }

    public static String encodeChanInvite(String id, String title) {
        String t = title == null ? "" : title.replace('\n', ' ').trim();
        if (t.length() > 48) t = t.substring(0, 48);
        return PREFIX_CHAN_INVITE + id + "\n" + t;
    }

    public static String[] parseChanInvite(String content) {
        if (content == null || !content.startsWith(PREFIX_CHAN_INVITE)) return null;
        String body = content.substring(PREFIX_CHAN_INVITE.length());
        int nl = body.indexOf('\n');
        String id = nl >= 0 ? body.substring(0, nl).trim() : body.trim();
        String title = nl >= 0 ? body.substring(nl + 1).trim() : id;
        if (!Channels.isValidId(id)) return null;
        if (title.isEmpty()) title = id;
        return new String[]{id, title};
    }

    public static String encodeChanAccept(String id) {
        return PREFIX_CHAN_ACCEPT + id;
    }

    public static String parseChanAccept(String content) {
        if (content == null || !content.startsWith(PREFIX_CHAN_ACCEPT)) return null;
        String id = content.substring(PREFIX_CHAN_ACCEPT.length()).trim();
        return Channels.isValidId(id) ? id : null;
    }

    public static String encodeChanDecline(String id) {
        return PREFIX_CHAN_DECLINE + id;
    }

    public static String parseChanDecline(String content) {
        if (content == null || !content.startsWith(PREFIX_CHAN_DECLINE)) return null;
        String id = content.substring(PREFIX_CHAN_DECLINE.length()).trim();
        return Channels.isValidId(id) ? id : null;
    }

    public static boolean isControl(String content) {
        return content != null && (content.startsWith(PREFIX_READ)
                || content.startsWith(PREFIX_CHAN_INVITE)
                || content.startsWith(PREFIX_CHAN_ACCEPT)
                || content.startsWith(PREFIX_CHAN_DECLINE));
    }

    public static boolean isVoice(String content) {
        return content != null && content.startsWith(PREFIX_VOICE);
    }

    public static boolean isOversizedForBluetooth(String content) {
        if (content == null) return false;
        if (isVoice(content)) return true;
        return content.length() > 2048;
    }
}
