package com.sec.vault.crypto;

import android.util.Base64;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Arrays;

import javax.crypto.Cipher;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/** AES-GCM + PBKDF2 helpers for vault / cache. */
public final class AesGcm {
    private static final int IV = 12;
    private static final int TAG = 128;
    private static final int PBKDF_ITERS = 310_000;

    private AesGcm() {}

    public static String encrypt(byte[] key, String plaintext) throws Exception {
        return encryptBytes(key, plaintext.getBytes(StandardCharsets.UTF_8));
    }

    public static String encryptBytes(byte[] key, byte[] plaintext) throws Exception {
        byte[] iv = new byte[IV];
        new SecureRandom().nextBytes(iv);
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(TAG, iv));
        byte[] ct = c.doFinal(plaintext);
        ByteBuffer buf = ByteBuffer.allocate(iv.length + ct.length);
        buf.put(iv);
        buf.put(ct);
        return Base64.encodeToString(buf.array(), Base64.NO_WRAP);
    }

    public static String decrypt(byte[] key, String payload) throws Exception {
        return new String(decryptBytes(key, payload), StandardCharsets.UTF_8);
    }

    public static byte[] decryptBytes(byte[] key, String payload) throws Exception {
        byte[] all = Base64.decode(payload, Base64.NO_WRAP);
        ByteBuffer buf = ByteBuffer.wrap(all);
        byte[] iv = new byte[IV];
        buf.get(iv);
        byte[] ct = new byte[buf.remaining()];
        buf.get(ct);
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(TAG, iv));
        return c.doFinal(ct);
    }

    public static byte[] pbkdf2(char[] password, byte[] salt) throws Exception {
        PBEKeySpec spec = new PBEKeySpec(password, salt, PBKDF_ITERS, 256);
        SecretKeyFactory skf = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256");
        byte[] out = skf.generateSecret(spec).getEncoded();
        spec.clearPassword();
        return out;
    }

    public static boolean constantEquals(byte[] a, byte[] b) {
        if (a == null || b == null || a.length != b.length) return false;
        int r = 0;
        for (int i = 0; i < a.length; i++) r |= a[i] ^ b[i];
        return r == 0;
    }

    public static void wipe(byte[] b) {
        if (b != null) Arrays.fill(b, (byte) 0);
    }
}
