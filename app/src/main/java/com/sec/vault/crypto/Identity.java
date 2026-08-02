package com.sec.vault.crypto;

import com.sec.vault.nostr.Bech32;
import com.sec.vault.nostr.Hex;
import com.sec.vault.nostr.NostrCrypto;

import java.util.Arrays;

/**
 * In-memory identity after unlock.
 * Private key is a wipeable {@code byte[]} — never stored as hex/nsec String.
 */
public final class Identity {
    /** Wipeable secret — use {@link #wipe()} on lock. Do not encode to String. */
    public byte[] privKey;
    public final byte[] pubKey;
    public final String pubHex;
    public final String npub;

    public Identity(byte[] privKey) {
        if (privKey == null || privKey.length != 32) {
            throw new IllegalArgumentException("clé invalide");
        }
        this.privKey = Arrays.copyOf(privKey, 32);
        this.pubKey = NostrCrypto.pubKeyXOnly(this.privKey);
        this.pubHex = Hex.encode(pubKey);
        this.npub = Bech32.encode("npub", pubKey);
    }

    public static Identity generate() {
        return new Identity(NostrCrypto.generatePrivKey());
    }

    public static Identity fromPrivHex(String hex) {
        byte[] raw = Hex.decode(hex.trim());
        try {
            return new Identity(raw);
        } finally {
            AesGcm.wipe(raw);
        }
    }

    /** Import nsec1… or raw hex. */
    public static Identity fromSecret(String raw) {
        if (raw == null) throw new IllegalArgumentException("clé vide");
        String s = raw.trim();
        if (s.length() >= 5 && s.regionMatches(true, 0, "nsec1", 0, 5)) {
            byte[] priv = Bech32.decode(s.toLowerCase());
            try {
                if (!"nsec".equalsIgnoreCase(Bech32.hrp(s.toLowerCase()))) {
                    throw new IllegalArgumentException("nsec invalide");
                }
                return new Identity(priv);
            } finally {
                AesGcm.wipe(priv);
            }
        }
        return fromPrivHex(s);
    }

    public void wipe() {
        AesGcm.wipe(privKey);
        privKey = new byte[0];
    }

    public boolean isWiped() {
        return privKey == null || privKey.length != 32;
    }
}
