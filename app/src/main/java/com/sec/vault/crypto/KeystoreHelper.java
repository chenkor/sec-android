package com.sec.vault.crypto;

import android.os.Build;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import java.nio.ByteBuffer;
import java.security.KeyStore;
import java.security.SecureRandom;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * Android Keystore AES-GCM helpers.
 * <ul>
 *. <li>{@code sec_vault_master_v1}. Device-bound, no per-use auth (legacy / unlocked device)</li>
 *. <li>{@code sec_vault_auth_v2}. Requires biometric/credential for every decrypt</li>
 * </ul>
 */
public final class KeystoreHelper {
    private static final String ANDROID_KEYSTORE = "AndroidKeyStore";
    public static final String ALIAS_LEGACY = "sec_vault_master_v1";
    public static final String ALIAS_AUTH = "sec_vault_auth_v2";
    private static final int GCM_IV = 12;
    private static final int GCM_TAG = 128;

    private KeystoreHelper() {}

    public static void ensureKey() throws Exception {
        ensureLegacyKey();
    }

    public static void ensureLegacyKey() throws Exception {
        if (hasAlias(ALIAS_LEGACY)) return;
        generateKey(ALIAS_LEGACY, false);
    }

    public static void ensureAuthKey() throws Exception {
        if (hasAlias(ALIAS_AUTH)) return;
        generateKey(ALIAS_AUTH, true);
    }

    public static void deleteAuthKey() {
        try {
            KeyStore ks = KeyStore.getInstance(ANDROID_KEYSTORE);
            ks.load(null);
            if (ks.containsAlias(ALIAS_AUTH)) ks.deleteEntry(ALIAS_AUTH);
        } catch (Exception ignored) {
        }
    }

    public static void deleteLegacyKey() {
        try {
            KeyStore ks = KeyStore.getInstance(ANDROID_KEYSTORE);
            ks.load(null);
            if (ks.containsAlias(ALIAS_LEGACY)) ks.deleteEntry(ALIAS_LEGACY);
        } catch (Exception ignored) {
        }
    }

    public static void deleteAllVaultKeys() {
        deleteAuthKey();
        deleteLegacyKey();
    }

    private static boolean hasAlias(String alias) throws Exception {
        KeyStore ks = KeyStore.getInstance(ANDROID_KEYSTORE);
        ks.load(null);
        return ks.containsAlias(alias);
    }

    private static void generateKey(String alias, boolean requireAuth) throws Exception {
        KeyGenerator kg = KeyGenerator.getInstance(
                KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE);
        KeyGenParameterSpec.Builder b = new KeyGenParameterSpec.Builder(
                alias,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
               .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
               .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
               .setKeySize(256)
               .setRandomizedEncryptionRequired(true);

        // Neither key may be used while the screen is locked. For the legacy key
        // this is the only barrier against an attacker with the device in hand.
        if (Build.VERSION.SDK_INT >= 28) {
            b.setUnlockedDeviceRequired(true);
        }

        if (requireAuth) {
            b.setUserAuthenticationRequired(true);
            if (Build.VERSION.SDK_INT >= 30) {
                b.setUserAuthenticationParameters(0,
                        KeyProperties.AUTH_BIOMETRIC_STRONG
                                | KeyProperties.AUTH_DEVICE_CREDENTIAL);
            } else {
                // Every cryptographic use requires auth.
                b.setUserAuthenticationValidityDurationSeconds(-1);
            }
            // Enrolling a new biometric already requires the device credential,
            // which this key also accepts. So invalidating here would destroy
            // vaults without adding protection.
            if (Build.VERSION.SDK_INT >= 24) {
                b.setInvalidatedByBiometricEnrollment(false);
            }
        } else {
            b.setUserAuthenticationRequired(false);
        }
        kg.init(b.build());
        kg.generateKey();
    }

    private static SecretKey getKey(String alias) throws Exception {
        KeyStore ks = KeyStore.getInstance(ANDROID_KEYSTORE);
        ks.load(null);
        SecretKey key = (SecretKey) ks.getKey(alias, null);
        if (key == null) throw new IllegalStateException("keystore empty: " + alias);
        return key;
    }

    public static String encryptToBase64(byte[] plaintext) throws Exception {
        return encryptToBase64(ALIAS_LEGACY, plaintext);
    }

    public static String encryptToBase64(String alias, byte[] plaintext) throws Exception {
        if (ALIAS_AUTH.equals(alias)) ensureAuthKey();
        else ensureLegacyKey();
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, getKey(alias));
        byte[] iv = cipher.getIV();
        byte[] ct = cipher.doFinal(plaintext);
        ByteBuffer buf = ByteBuffer.allocate(iv.length + ct.length);
        buf.put(iv);
        buf.put(ct);
        return Base64.encodeToString(buf.array(), Base64.NO_WRAP);
    }

    public static byte[] decryptFromBase64(String payload) throws Exception {
        return decryptFromBase64(ALIAS_LEGACY, payload);
    }

    public static byte[] decryptFromBase64(String alias, String payload) throws Exception {
        byte[] all = Base64.decode(payload, Base64.NO_WRAP);
        ByteBuffer buf = ByteBuffer.wrap(all);
        byte[] iv = new byte[GCM_IV];
        buf.get(iv);
        byte[] ct = new byte[buf.remaining()];
        buf.get(ct);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, getKey(alias), new GCMParameterSpec(GCM_TAG, iv));
        return cipher.doFinal(ct);
    }

    /**
     * Prepare a Cipher for biometric encrypt into an auth-bound blob.
     * Pass it to {@link androidx.biometric.BiometricPrompt} as a CryptoObject,
     * then call {@link #finishEncrypt(Cipher, byte[])} after success.
     * Do not call {@link Cipher#doFinal} without a prompt. Auth-bound keys
     * require user authentication for every use.
     */
    public static Cipher beginAuthEncrypt() throws Exception {
        ensureAuthKey();
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, getKey(ALIAS_AUTH));
        return cipher;
    }

    public static String finishEncrypt(Cipher cipher, byte[] plaintext) throws Exception {
        byte[] iv = cipher.getIV();
        if (iv == null || iv.length != GCM_IV) {
            throw new IllegalStateException("Missing GCM IV");
        }
        byte[] ct = cipher.doFinal(plaintext);
        ByteBuffer buf = ByteBuffer.allocate(iv.length + ct.length);
        buf.put(iv);
        buf.put(ct);
        return Base64.encodeToString(buf.array(), Base64.NO_WRAP);
    }

    /**
     * Prepare a Cipher for biometric decrypt of an auth-wrapped blob.
     * Call {@link #finishDecrypt(Cipher, String)} after BiometricPrompt success.
     */
    public static Cipher beginAuthDecrypt(String payload) throws Exception {
        ensureAuthKey();
        byte[] all = Base64.decode(payload, Base64.NO_WRAP);
        ByteBuffer buf = ByteBuffer.wrap(all);
        byte[] iv = new byte[GCM_IV];
        buf.get(iv);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, getKey(ALIAS_AUTH), new GCMParameterSpec(GCM_TAG, iv));
        return cipher;
    }

    public static byte[] finishDecrypt(Cipher cipher, String payload) throws Exception {
        byte[] all = Base64.decode(payload, Base64.NO_WRAP);
        ByteBuffer buf = ByteBuffer.wrap(all);
        buf.position(GCM_IV);
        byte[] ct = new byte[buf.remaining()];
        buf.get(ct);
        return cipher.doFinal(ct);
    }

    public static byte[] randomBytes(int n) {
        byte[] out = new byte[n];
        new SecureRandom().nextBytes(out);
        return out;
    }
}
