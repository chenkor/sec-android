package com.sec.vault.nostr;

public final class Hex {
    private Hex() {}

    public static String encode(byte[] data) {
        StringBuilder sb = new StringBuilder(data.length * 2);
        for (byte b : data) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    public static byte[] decode(String hex) {
        String clean = hex.replaceFirst("^0x", "").replaceAll("\\s+", "");
        if (clean.length() % 2 != 0) throw new IllegalArgumentException("hex");
        byte[] out = new byte[clean.length() / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) Integer.parseInt(clean.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }
}
