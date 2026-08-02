package com.sec.vault.nostr;

import org.bouncycastle.crypto.engines.ChaCha7539Engine;
import org.bouncycastle.crypto.macs.HMac;
import org.bouncycastle.crypto.params.KeyParameter;
import org.bouncycastle.crypto.params.ParametersWithIV;
import org.bouncycastle.crypto.digests.SHA256Digest;
import org.bouncycastle.jce.ECNamedCurveTable;
import org.bouncycastle.jce.spec.ECNamedCurveParameterSpec;
import org.bouncycastle.math.ec.ECPoint;
import org.bouncycastle.crypto.agreement.ECDHBasicAgreement;
import org.bouncycastle.crypto.params.ECDomainParameters;
import org.bouncycastle.crypto.params.ECPrivateKeyParameters;
import org.bouncycastle.crypto.params.ECPublicKeyParameters;
import org.bouncycastle.util.BigIntegers;

import android.util.Base64;

import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Arrays;

/**
 * NIP-44 v2 (padded ChaCha20 + HMAC-SHA256).
 * Conversation key = HKDF-Extract(salt="nip44-v2", IKM=ECDH_x).
 */
public final class Nip44 {
    private static final byte VERSION = 2;
    private static final int MIN_PLAIN = 1;
    private static final int MAX_PLAIN = 65535;
    private static final byte[] SALT = "nip44-v2".getBytes(StandardCharsets.UTF_8);

    private Nip44() {}

    public static byte[] conversationKey(byte[] priv, byte[] theirPubXOnly) {
        byte[] sharedX = ecdhX(priv, theirPubXOnly);
        try {
            return hkdfExtract(SALT, sharedX);
        } finally {
            Arrays.fill(sharedX, (byte) 0);
        }
    }

    public static String encrypt(String plaintext, byte[] conversationKey) throws Exception {
        return encrypt(plaintext, conversationKey, randomBytes(32));
    }

    public static String encrypt(String plaintext, byte[] conversationKey, byte[] nonce32) throws Exception {
        if (nonce32 == null || nonce32.length != 32) throw new IllegalArgumentException("nonce");
        MessageKeys keys = messageKeys(conversationKey, nonce32);
        byte[] padded = pad(plaintext);
        byte[] ciphertext = chacha20(keys.chachaKey, keys.chachaNonce, padded);
        byte[] mac = hmacAad(keys.hmacKey, ciphertext, nonce32);
        ByteBuffer buf = ByteBuffer.allocate(1 + 32 + ciphertext.length + 32);
        buf.put(VERSION);
        buf.put(nonce32);
        buf.put(ciphertext);
        buf.put(mac);
        wipe(keys);
        return Base64.encodeToString(buf.array(), Base64.NO_WRAP);
    }

    public static String decrypt(String payload, byte[] conversationKey) throws Exception {
        byte[] data = Base64.decode(payload, Base64.NO_WRAP);
        if (data.length < 99 || data.length > 65603) throw new IllegalArgumentException("nip44 len");
        if (data[0] != VERSION) throw new IllegalArgumentException("nip44 ver");
        byte[] nonce = Arrays.copyOfRange(data, 1, 33);
        byte[] mac = Arrays.copyOfRange(data, data.length - 32, data.length);
        byte[] ciphertext = Arrays.copyOfRange(data, 33, data.length - 32);
        MessageKeys keys = messageKeys(conversationKey, nonce);
        byte[] calc = hmacAad(keys.hmacKey, ciphertext, nonce);
        if (!constantEquals(calc, mac)) {
            wipe(keys);
            throw new IllegalArgumentException("nip44 mac");
        }
        byte[] padded = chacha20(keys.chachaKey, keys.chachaNonce, ciphertext);
        wipe(keys);
        return unpad(padded);
    }

    public static String encryptFor(byte[] priv, byte[] theirPubXOnly, String plaintext) throws Exception {
        byte[] ck = conversationKey(priv, theirPubXOnly);
        try {
            return encrypt(plaintext, ck);
        } finally {
            Arrays.fill(ck, (byte) 0);
        }
    }

    public static String decryptFrom(byte[] priv, byte[] theirPubXOnly, String payload) throws Exception {
        byte[] ck = conversationKey(priv, theirPubXOnly);
        try {
            return decrypt(payload, ck);
        } finally {
            Arrays.fill(ck, (byte) 0);
        }
    }

    private static MessageKeys messageKeys(byte[] conversationKey, byte[] nonce32) {
        byte[] okm = hkdfExpand(conversationKey, nonce32, 76);
        MessageKeys k = new MessageKeys();
        k.chachaKey = Arrays.copyOfRange(okm, 0, 32);
        k.chachaNonce = Arrays.copyOfRange(okm, 32, 44);
        k.hmacKey = Arrays.copyOfRange(okm, 44, 76);
        Arrays.fill(okm, (byte) 0);
        return k;
    }

    private static byte[] pad(String plaintext) {
        byte[] unpadded = plaintext.getBytes(StandardCharsets.UTF_8);
        int len = unpadded.length;
        if (len < MIN_PLAIN || len > MAX_PLAIN) {
            throw new IllegalArgumentException("plaintext size");
        }
        int paddedLen = calcPaddedLen(len);
        ByteBuffer buf = ByteBuffer.allocate(2 + paddedLen).order(ByteOrder.BIG_ENDIAN);
        buf.putShort((short) len);
        buf.put(unpadded);
        // remaining zeros
        return buf.array();
    }

    private static String unpad(byte[] padded) {
        if (padded.length < 2) throw new IllegalArgumentException("pad");
        int unpaddedLen = ((padded[0] & 0xff) << 8) | (padded[1] & 0xff);
        if (unpaddedLen < MIN_PLAIN || unpaddedLen > MAX_PLAIN) throw new IllegalArgumentException("pad len");
        int expect = 2 + calcPaddedLen(unpaddedLen);
        if (padded.length != expect) throw new IllegalArgumentException("pad size");
        return new String(padded, 2, unpaddedLen, StandardCharsets.UTF_8);
    }

    private static int calcPaddedLen(int len) {
        if (len <= 32) return 32;
        int nextPower = 1 << (32 - Integer.numberOfLeadingZeros(len - 1));
        int chunk = nextPower <= 256 ? 32 : nextPower / 8;
        return chunk * (((len - 1) / chunk) + 1);
    }

    private static byte[] chacha20(byte[] key, byte[] nonce12, byte[] input) {
        ChaCha7539Engine eng = new ChaCha7539Engine();
        eng.init(true, new ParametersWithIV(new KeyParameter(key), nonce12));
        byte[] out = new byte[input.length];
        eng.processBytes(input, 0, input.length, out, 0);
        return out;
    }

    private static byte[] hmacAad(byte[] key, byte[] message, byte[] aad32) {
        byte[] combined = new byte[aad32.length + message.length];
        System.arraycopy(aad32, 0, combined, 0, aad32.length);
        System.arraycopy(message, 0, combined, aad32.length, message.length);
        HMac hmac = new HMac(new SHA256Digest());
        hmac.init(new KeyParameter(key));
        hmac.update(combined, 0, combined.length);
        byte[] out = new byte[32];
        hmac.doFinal(out, 0);
        return out;
    }

    /** HKDF-Extract(salt, ikm) = HMAC-SHA256(salt, ikm) */
    private static byte[] hkdfExtract(byte[] salt, byte[] ikm) {
        HMac hmac = new HMac(new SHA256Digest());
        hmac.init(new KeyParameter(salt));
        hmac.update(ikm, 0, ikm.length);
        byte[] out = new byte[32];
        hmac.doFinal(out, 0);
        return out;
    }

    /** HKDF-Expand(prk, info, len) */
    private static byte[] hkdfExpand(byte[] prk, byte[] info, int length) {
        HMac hmac = new HMac(new SHA256Digest());
        byte[] out = new byte[length];
        byte[] t = new byte[0];
        int offset = 0;
        byte counter = 1;
        while (offset < length) {
            hmac.init(new KeyParameter(prk));
            hmac.update(t, 0, t.length);
            if (info != null) hmac.update(info, 0, info.length);
            hmac.update(counter);
            t = new byte[32];
            hmac.doFinal(t, 0);
            int copy = Math.min(32, length - offset);
            System.arraycopy(t, 0, out, offset, copy);
            offset += copy;
            counter++;
        }
        return out;
    }

    /** Raw ECDH x-coordinate (not hashed) — required by NIP-44. */
    private static byte[] ecdhX(byte[] priv, byte[] theirPubXOnly) {
        ECNamedCurveParameterSpec spec = ECNamedCurveTable.getParameterSpec("secp256k1");
        ECDomainParameters domain = new ECDomainParameters(
                spec.getCurve(), spec.getG(), spec.getN(), spec.getH());
        BigInteger d = new BigInteger(1, priv);
        ECPrivateKeyParameters privParams = new ECPrivateKeyParameters(d, domain);
        byte[] compressed = new byte[33];
        compressed[0] = 0x02;
        System.arraycopy(theirPubXOnly, 0, compressed, 1, 32);
        ECPoint pub = spec.getCurve().decodePoint(compressed);
        ECPublicKeyParameters pubParams = new ECPublicKeyParameters(pub, domain);
        ECDHBasicAgreement agreement = new ECDHBasicAgreement();
        agreement.init(privParams);
        BigInteger shared = agreement.calculateAgreement(pubParams);
        return BigIntegers.asUnsignedByteArray(32, shared);
    }

    private static byte[] randomBytes(int n) {
        byte[] out = new byte[n];
        new SecureRandom().nextBytes(out);
        return out;
    }

    private static boolean constantEquals(byte[] a, byte[] b) {
        if (a == null || b == null || a.length != b.length) return false;
        int r = 0;
        for (int i = 0; i < a.length; i++) r |= a[i] ^ b[i];
        return r == 0;
    }

    private static void wipe(MessageKeys k) {
        if (k == null) return;
        Arrays.fill(k.chachaKey, (byte) 0);
        Arrays.fill(k.chachaNonce, (byte) 0);
        Arrays.fill(k.hmacKey, (byte) 0);
    }

    private static final class MessageKeys {
        byte[] chachaKey;
        byte[] chachaNonce;
        byte[] hmacKey;
    }
}
