package com.sec.vault.nostr;

import org.bouncycastle.crypto.agreement.ECDHBasicAgreement;
import org.bouncycastle.crypto.digests.SHA256Digest;
import org.bouncycastle.crypto.engines.AESEngine;
import org.bouncycastle.crypto.modes.CBCBlockCipher;
import org.bouncycastle.crypto.paddings.PKCS7Padding;
import org.bouncycastle.crypto.paddings.PaddedBufferedBlockCipher;
import org.bouncycastle.crypto.params.ECDomainParameters;
import org.bouncycastle.crypto.params.ECPrivateKeyParameters;
import org.bouncycastle.crypto.params.ECPublicKeyParameters;
import org.bouncycastle.crypto.params.KeyParameter;
import org.bouncycastle.crypto.params.ParametersWithIV;
import org.bouncycastle.jce.ECNamedCurveTable;
import org.bouncycastle.jce.spec.ECNamedCurveParameterSpec;
import org.bouncycastle.math.ec.ECPoint;
import org.bouncycastle.util.BigIntegers;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;

import android.util.Base64;

import fr.acinq.secp256k1.Secp256k1;

public final class NostrCrypto {
    private static final Secp256k1 SECP = Secp256k1.get();

    private NostrCrypto() {}

    public static byte[] generatePrivKey() {
        byte[] priv = new byte[32];
        SecureRandom rnd = new SecureRandom();
        for (int i = 0; i < 16; i++) {
            rnd.nextBytes(priv);
            if (SECP.secKeyVerify(priv)) return priv;
        }
        throw new IllegalStateException("keygen failed");
    }

    public static byte[] pubKeyXOnly(byte[] priv) {
        byte[] pub = SECP.pubkeyCreate(priv);
        byte[] compressed = pub.length == 33 ? pub : SECP.pubKeyCompress(pub);
        return Arrays.copyOfRange(compressed, 1, 33);
    }

    public static byte[] signSchnorr(byte[] msg32, byte[] priv) {
        byte[] aux = new byte[32];
        new SecureRandom().nextBytes(aux);
        return SECP.signSchnorr(msg32, priv, aux);
    }

    public static boolean verifySchnorr(byte[] sig, byte[] msg32, byte[] pubXOnly) {
        return SECP.verifySchnorr(sig, msg32, pubXOnly);
    }

    public static byte[] sha256(byte[] data) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(data);
        } catch (Exception e) {
            SHA256Digest d = new SHA256Digest();
            d.update(data, 0, data.length);
            byte[] out = new byte[32];
            d.doFinal(out, 0);
            return out;
        }
    }

    public static String nip04Encrypt(byte[] priv, byte[] theirPubXOnly, String plaintext) throws Exception {
        byte[] shared = ecdhSharedX(priv, theirPubXOnly);
        byte[] iv = new byte[16];
        new SecureRandom().nextBytes(iv);
        byte[] ct = aesCbc(true, shared, iv, plaintext.getBytes(StandardCharsets.UTF_8));
        return Base64.encodeToString(ct, Base64.NO_WRAP)
                + "?iv=" + Base64.encodeToString(iv, Base64.NO_WRAP);
    }

    public static String nip04Decrypt(byte[] priv, byte[] theirPubXOnly, String payload) throws Exception {
        String[] parts = payload.split("\\?iv=");
        if (parts.length != 2) throw new IllegalArgumentException("nip04");
        byte[] ct = Base64.decode(parts[0], Base64.NO_WRAP);
        byte[] iv = Base64.decode(parts[1], Base64.NO_WRAP);
        byte[] shared = ecdhSharedX(priv, theirPubXOnly);
        byte[] pt = aesCbc(false, shared, iv, ct);
        return new String(pt, StandardCharsets.UTF_8);
    }

    private static byte[] ecdhSharedX(byte[] priv, byte[] theirPubXOnly) {
        try {
            byte[] compressed = new byte[33];
            compressed[0] = 0x02;
            System.arraycopy(theirPubXOnly, 0, compressed, 1, 32);
            byte[] secret = SECP.ecdh(priv, compressed);
            if (secret != null && secret.length >= 32) {
                return Arrays.copyOf(secret, 32);
            }
        } catch (Throwable ignored) {
        }
        return ecdhBc(priv, theirPubXOnly);
    }

    private static byte[] ecdhBc(byte[] priv, byte[] theirPubXOnly) {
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

    private static byte[] aesCbc(boolean encrypt, byte[] key, byte[] iv, byte[] input) throws Exception {
        PaddedBufferedBlockCipher cipher = new PaddedBufferedBlockCipher(
                CBCBlockCipher.newInstance(AESEngine.newInstance()), new PKCS7Padding());
        cipher.init(encrypt, new ParametersWithIV(new KeyParameter(key), iv));
        byte[] out = new byte[cipher.getOutputSize(input.length)];
        int len = cipher.processBytes(input, 0, input.length, out, 0);
        len += cipher.doFinal(out, len);
        return Arrays.copyOf(out, len);
    }
}
