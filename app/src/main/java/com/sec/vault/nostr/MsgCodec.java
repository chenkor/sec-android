package com.sec.vault.nostr;

import com.sec.vault.data.LocalStore;

import java.io.UnsupportedEncodingException;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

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
    /**
     * Server moderation (desktop parity): \u0001CM:{op}\\n{serverId}\\n{targetPub}
     * ops: admin | unadmin | kick | ban | unban | mute | unmute | transfer | delete
     */
    public static final String PREFIX_CHAN_MOD = "\u0001CM:";
    /**
     * Server role sync (desktop parity):
     * \u0001CS:{id}\\n{staff}\\n{adminsCsv}\\n{bansCsv}\\n{mutesCsv}\\n{membersCsv}\\n{roomsCsv}
     * roomsCsv = id:title,id:title (title via encodeURIComponent)
     */
    public static final String PREFIX_CHAN_SYNC = "\u0001CS:";
    /** Server room create: \u0001CR:add\\n{serverId}\\n{roomId}\\n{title} */
    public static final String PREFIX_CHAN_ROOM = "\u0001CR:";
    /** Profile card: \u0001P:name\navatarBase64 (avatar may be empty). */
    public static final String PREFIX_PROFILE = "\u0001P:";

    /** Max raw audio bytes (~12s Opus/AAC). Under NIP-44 plaintext limit. */
    public static final int MAX_VOICE_BYTES = 36_000;
    /** Max recording duration. */
    public static final int MAX_VOICE_MS = 12_000;
    /** Keep in step with desktop msgcodec.js. */
    public static final int MAX_PROFILE_NAME = 64;
    public static final int MAX_AVATAR_BYTES = 20_000;

    private static final Pattern PUB_RE = Pattern.compile("^[0-9a-f]{64}$");
    private static final Set<String> MOD_OPS = Set.of(
            "admin", "unadmin", "kick", "ban", "unban", "mute", "unmute", "transfer", "delete");

    public static final class ChanMod {
        public final String op;
        public final String id;
        public final String target;

        public ChanMod(String op, String id, String target) {
            this.op = op;
            this.id = id;
            this.target = target;
        }
    }

    public static final class ChanSync {
        public final String id;
        public final String staff;
        public final List<String> admins;
        public final List<String> bans;
        public final List<String> mutes;
        public final List<String> members;
        public final List<LocalStore.Room> rooms;

        public ChanSync(String id, String staff,
                        List<String> admins, List<String> bans,
                        List<String> mutes, List<String> members,
                        List<LocalStore.Room> rooms) {
            this.id = id;
            this.staff = staff;
            this.admins = admins;
            this.bans = bans;
            this.mutes = mutes;
            this.members = members;
            this.rooms = rooms;
        }
    }

    public static final class ChanRoomAdd {
        public final String serverId;
        public final String roomId;
        public final String title;

        public ChanRoomAdd(String serverId, String roomId, String title) {
            this.serverId = serverId;
            this.roomId = roomId;
            this.title = title;
        }
    }

    private MsgCodec() {}

    public static boolean isValidPubHex(String pub) {
        return pub != null && PUB_RE.matcher(pub).matches();
    }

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

    public static String encodeVoice(byte[] audioBytes) {
        return PREFIX_VOICE + android.util.Base64.encodeToString(audioBytes, android.util.Base64.NO_WRAP);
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

    public static String encodeChanMod(String op, String id, String targetPub) {
        String o = op == null ? "" : op.toLowerCase(Locale.ROOT).trim();
        String sid = id == null ? "" : id.trim();
        String target = targetPub == null ? "" : targetPub.toLowerCase(Locale.ROOT).trim();
        if (!MOD_OPS.contains(o) || !Channels.isValidId(sid) || !isValidPubHex(target)) return "";
        return PREFIX_CHAN_MOD + o + "\n" + sid + "\n" + target;
    }

    public static ChanMod parseChanMod(String content) {
        if (content == null || !content.startsWith(PREFIX_CHAN_MOD)) return null;
        String[] lines = content.substring(PREFIX_CHAN_MOD.length()).split("\n", -1);
        String op = lines.length > 0 ? lines[0].trim().toLowerCase(Locale.ROOT) : "";
        String id = lines.length > 1 ? lines[1].trim() : "";
        String target = lines.length > 2 ? lines[2].trim().toLowerCase(Locale.ROOT) : "";
        if (!MOD_OPS.contains(op) || !Channels.isValidId(id) || !isValidPubHex(target)) return null;
        return new ChanMod(op, id, target);
    }

    public static String encodeChanSync(String id, String staff,
                                       List<String> admins, List<String> bans,
                                       List<String> mutes, List<String> members,
                                       List<LocalStore.Room> rooms) {
        String sid = id == null ? "" : id.trim();
        String st = staff == null ? "" : staff.toLowerCase(Locale.ROOT).trim();
        if (!Channels.isValidId(sid) || !isValidPubHex(st)) return "";
        return PREFIX_CHAN_SYNC + sid + "\n" + st + "\n"
                + csvPubs(admins) + "\n"
                + csvPubs(bans) + "\n"
                + csvPubs(mutes) + "\n"
                + csvPubs(members) + "\n"
                + csvRooms(rooms);
    }

    public static ChanSync parseChanSync(String content) {
        if (content == null || !content.startsWith(PREFIX_CHAN_SYNC)) return null;
        String[] lines = content.substring(PREFIX_CHAN_SYNC.length()).split("\n", -1);
        String id = lines.length > 0 ? lines[0].trim() : "";
        String staff = lines.length > 1 ? lines[1].trim().toLowerCase(Locale.ROOT) : "";
        if (!Channels.isValidId(id) || !isValidPubHex(staff)) return null;
        return new ChanSync(
                id,
                staff,
                parseCsvPubs(lines.length > 2 ? lines[2] : null),
                parseCsvPubs(lines.length > 3 ? lines[3] : null),
                parseCsvPubs(lines.length > 4 ? lines[4] : null),
                parseCsvPubs(lines.length > 5 ? lines[5] : null),
                parseCsvRooms(lines.length > 6 ? lines[6] : null));
    }

    public static String encodeChanRoomAdd(String serverId, String roomId, String title) {
        String sid = serverId == null ? "" : serverId.trim();
        String rid = roomId == null ? "" : roomId.trim();
        String t = title == null || title.trim().isEmpty() ? rid : title.trim();
        if (t.length() > 48) t = t.substring(0, 48);
        if (!Channels.isValidId(sid) || !Channels.isValidId(rid)) return "";
        return PREFIX_CHAN_ROOM + "add\n" + sid + "\n" + rid + "\n" + t;
    }

    public static ChanRoomAdd parseChanRoomAdd(String content) {
        if (content == null || !content.startsWith(PREFIX_CHAN_ROOM)) return null;
        String[] lines = content.substring(PREFIX_CHAN_ROOM.length()).split("\n", -1);
        String op = lines.length > 0 ? lines[0].trim() : "";
        String serverId = lines.length > 1 ? lines[1].trim() : "";
        String roomId = lines.length > 2 ? lines[2].trim() : "";
        String title = lines.length > 3 ? lines[3].trim() : roomId;
        if (!"add".equals(op) || !Channels.isValidId(serverId) || !Channels.isValidId(roomId)) {
            return null;
        }
        if (title.isEmpty()) title = roomId;
        if (title.length() > 48) title = title.substring(0, 48);
        return new ChanRoomAdd(serverId, roomId, title);
    }

    private static String csvPubs(List<String> list) {
        if (list == null || list.isEmpty()) return "";
        LinkedHashSet<String> uniq = new LinkedHashSet<>();
        for (String p : list) {
            if (p == null) continue;
            String x = p.toLowerCase(Locale.ROOT).trim();
            if (isValidPubHex(x)) uniq.add(x);
        }
        return String.join(",", uniq);
    }

    private static List<String> parseCsvPubs(String line) {
        List<String> out = new ArrayList<>();
        if (line == null || line.isEmpty()) return out;
        LinkedHashSet<String> uniq = new LinkedHashSet<>();
        for (String part : line.split(",")) {
            String p = part.trim().toLowerCase(Locale.ROOT);
            if (isValidPubHex(p)) uniq.add(p);
        }
        out.addAll(uniq);
        return out;
    }

    private static String csvRooms(List<LocalStore.Room> rooms) {
        if (rooms == null || rooms.isEmpty()) return "";
        List<String> parts = new ArrayList<>();
        for (LocalStore.Room r : rooms) {
            if (r == null || r.id == null) continue;
            String id = r.id.trim();
            if (!Channels.isValidId(id)) continue;
            String title = r.title == null || r.title.isEmpty() ? id : r.title;
            if (title.length() > 48) title = title.substring(0, 48);
            parts.add(id + ":" + urlEncode(title));
        }
        return String.join(",", parts);
    }

    private static List<LocalStore.Room> parseCsvRooms(String line) {
        List<LocalStore.Room> out = new ArrayList<>();
        if (line == null || line.isEmpty()) return out;
        LinkedHashSet<String> seen = new LinkedHashSet<>();
        for (String part : line.split(",")) {
            int i = part.indexOf(':');
            String id = (i >= 0 ? part.substring(0, i) : part).trim();
            if (!Channels.isValidId(id) || seen.contains(id)) continue;
            seen.add(id);
            String title = id;
            if (i >= 0) {
                String raw = part.substring(i + 1).trim();
                title = urlDecode(raw);
                if (title.isEmpty()) title = id;
            }
            if (title.length() > 48) title = title.substring(0, 48);
            out.add(new LocalStore.Room(id, title));
        }
        return out;
    }

    private static String urlEncode(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8").replace("+", "%20");
        } catch (UnsupportedEncodingException e) {
            return s;
        }
    }

    private static String urlDecode(String s) {
        try {
            return URLDecoder.decode(s, "UTF-8");
        } catch (Exception e) {
            return s;
        }
    }

    /**
     * A profile card sent to a contact over the encrypted DM channel, so a name and
     * picture reach the people you paired with without publishing them to relays.
     */
    public static String encodeProfile(String name, String avatarB64) {
        String n = name == null ? "" : name.replace('\n', ' ').trim();
        if (n.length() > MAX_PROFILE_NAME) n = n.substring(0, MAX_PROFILE_NAME);
        String a = avatarB64 == null ? "" : avatarB64.replaceAll("\\s", "");
        return PREFIX_PROFILE + n + "\n" + a;
    }

    /** Returns {name, avatarBase64}; avatar entry is "" when absent or bogus. */
    public static String[] parseProfile(String content) {
        if (content == null || !content.startsWith(PREFIX_PROFILE)) return null;
        String body = content.substring(PREFIX_PROFILE.length());
        int nl = body.indexOf('\n');
        String name = nl >= 0 ? body.substring(0, nl).trim() : body.trim();
        if (name.length() > MAX_PROFILE_NAME) name = name.substring(0, MAX_PROFILE_NAME);
        String b64 = nl >= 0 ? body.substring(nl + 1).replaceAll("\\s", "") : "";
        if (!b64.isEmpty()) {
            try {
                byte[] raw = android.util.Base64.decode(b64, android.util.Base64.NO_WRAP);
                if (raw.length == 0 || raw.length > MAX_AVATAR_BYTES + 4096) b64 = "";
            } catch (Exception e) {
                b64 = "";
            }
        }
        return new String[]{name, b64};
    }

    public static boolean isControl(String content) {
        return content != null && (content.startsWith(PREFIX_READ)
                || content.startsWith(PREFIX_CHAN_INVITE)
                || content.startsWith(PREFIX_CHAN_ACCEPT)
                || content.startsWith(PREFIX_CHAN_DECLINE)
                || content.startsWith(PREFIX_CHAN_MOD)
                || content.startsWith(PREFIX_CHAN_SYNC)
                || content.startsWith(PREFIX_CHAN_ROOM)
                || content.startsWith(PREFIX_PROFILE));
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
