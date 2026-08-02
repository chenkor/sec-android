package com.sec.vault.nostr;

/** Minimal Bech32 (BIP-173) for npub/nsec. */
public final class Bech32 {
    private static final String CHARSET = "qpzry9x8gf2tvdw0s3jn54khce6mua7l";

    private Bech32() {}

    public static String encode(String hrp, byte[] data) {
        byte[] values = convertBits(data, 8, 5, true);
        byte[] checksum = createChecksum(hrp, values);
        StringBuilder sb = new StringBuilder(hrp).append('1');
        for (byte v : values) sb.append(CHARSET.charAt(v));
        for (byte v : checksum) sb.append(CHARSET.charAt(v));
        return sb.toString();
    }

    public static byte[] decode(String bech) {
        int pos = bech.lastIndexOf('1');
        if (pos < 1) throw new IllegalArgumentException("bech32");
        String hrp = bech.substring(0, pos);
        String dataPart = bech.substring(pos + 1);
        byte[] data = new byte[dataPart.length()];
        for (int i = 0; i < dataPart.length(); i++) {
            int c = CHARSET.indexOf(dataPart.charAt(i));
            if (c < 0) throw new IllegalArgumentException("bech32 char");
            data[i] = (byte) c;
        }
        if (!verifyChecksum(hrp, data)) throw new IllegalArgumentException("checksum");
        byte[] values = new byte[data.length - 6];
        System.arraycopy(data, 0, values, 0, values.length);
        return convertBits(values, 5, 8, false);
    }

    public static String hrp(String bech) {
        int pos = bech.lastIndexOf('1');
        return bech.substring(0, pos);
    }

    private static byte[] convertBits(byte[] data, int from, int to, boolean pad) {
        int acc = 0;
        int bits = 0;
        int maxv = (1 << to) - 1;
        java.util.ArrayList<Byte> ret = new java.util.ArrayList<>();
        for (byte b : data) {
            int value = b & 0xff;
            acc = (acc << from) | value;
            bits += from;
            while (bits >= to) {
                bits -= to;
                ret.add((byte) ((acc >> bits) & maxv));
            }
        }
        if (pad) {
            if (bits > 0) ret.add((byte) ((acc << (to - bits)) & maxv));
        } else if (bits >= from || ((acc << (to - bits)) & maxv) != 0) {
            // ignore dangling bits for nostr payloads
        }
        byte[] out = new byte[ret.size()];
        for (int i = 0; i < ret.size(); i++) out[i] = ret.get(i);
        return out;
    }

    private static byte[] createChecksum(String hrp, byte[] values) {
        byte[] enc = new byte[values.length + 6];
        System.arraycopy(values, 0, enc, 0, values.length);
        int polymod = polymod(hrpExpand(hrp), enc) ^ 1;
        byte[] checksum = new byte[6];
        for (int i = 0; i < 6; i++) {
            checksum[i] = (byte) ((polymod >> (5 * (5 - i))) & 31);
        }
        return checksum;
    }

    private static boolean verifyChecksum(String hrp, byte[] data) {
        return polymod(hrpExpand(hrp), data) == 1;
    }

    private static byte[] hrpExpand(String hrp) {
        byte[] ret = new byte[hrp.length() * 2 + 1];
        for (int i = 0; i < hrp.length(); i++) {
            ret[i] = (byte) (hrp.charAt(i) >> 5);
            ret[i + hrp.length() + 1] = (byte) (hrp.charAt(i) & 31);
        }
        ret[hrp.length()] = 0;
        return ret;
    }

    private static int polymod(byte[] hrpExpand, byte[] values) {
        int[] GEN = {0x3b6a57b2, 0x26508e6d, 0x1ea119fa, 0x3d4233dd, 0x2a1462b3};
        int chk = 1;
        for (byte v : hrpExpand) {
            int b = chk >> 25;
            chk = ((chk & 0x1ffffff) << 5) ^ (v & 0xff);
            for (int i = 0; i < 5; i++) if (((b >> i) & 1) != 0) chk ^= GEN[i];
        }
        for (byte v : values) {
            int b = chk >> 25;
            chk = ((chk & 0x1ffffff) << 5) ^ (v & 0xff);
            for (int i = 0; i < 5; i++) if (((b >> i) & 1) != 0) chk ^= GEN[i];
        }
        return chk;
    }
}
