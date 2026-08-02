package com.sec.vault.crypto;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;

import androidx.security.crypto.EncryptedSharedPreferences;
import androidx.security.crypto.MasterKey;

import java.util.Arrays;

import javax.crypto.Cipher;

/**
 * Vault: never auto-opens.
 * Wrap modes (crypto gates):
 * <ul>
 *   <li>{@code keystore} — Keystore v1 (device-bound)</li>
 *   <li>{@code password} — PBKDF2-AES-GCM (password required to unwrap)</li>
 *   <li>{@code biometric} — Keystore v2 auth-bound (biometric/credential Cipher)</li>
 * </ul>
 * Password + biometric UI: blobs stay password-wrapped; biometric is enforced at gate.
 */
public final class Vault {
    private static final String PREFS = "sec_vault_enc";
    private static final String KEY_ID_BLOB = "identity_blob";
    private static final String KEY_DEK_BLOB = "dek_blob";
    private static final String KEY_READY = "ready";
    private static final String KEY_PWD_ON = "pwd_on";
    private static final String KEY_BIO_ON = "bio_on";
    private static final String KEY_PWD_SALT = "pwd_salt";
    private static final String KEY_WRAP = "wrap_mode";

    public static final String WRAP_KEYSTORE = "keystore";
    public static final String WRAP_PASSWORD = "password";
    public static final String WRAP_BIOMETRIC = "biometric";

    public static final class UnlockResult {
        public final Identity identity;
        public final byte[] dataKey;

        public UnlockResult(Identity identity, byte[] dataKey) {
            this.identity = identity;
            this.dataKey = dataKey;
        }
    }

    private final SharedPreferences prefs;
    private Identity identity;
    private byte[] dataKey;

    public Vault(Context context) throws Exception {
        MasterKey masterKey = new MasterKey.Builder(context)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build();
        prefs = EncryptedSharedPreferences.create(
                context,
                PREFS,
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        );
        KeystoreHelper.ensureLegacyKey();
        if (!prefs.contains(KEY_WRAP) && prefs.getBoolean(KEY_READY, false)) {
            prefs.edit().putString(KEY_WRAP, WRAP_KEYSTORE).apply();
        }
    }

    public boolean hasAccount() {
        return prefs.getBoolean(KEY_READY, false)
                && prefs.contains(KEY_ID_BLOB)
                && prefs.contains(KEY_DEK_BLOB);
    }

    public String wrapMode() {
        return prefs.getString(KEY_WRAP, WRAP_KEYSTORE);
    }

    public boolean isPasswordRequired() {
        return WRAP_PASSWORD.equals(wrapMode()) || prefs.getBoolean(KEY_PWD_ON, false);
    }

    public boolean isBiometricRequired() {
        return WRAP_BIOMETRIC.equals(wrapMode()) || prefs.getBoolean(KEY_BIO_ON, false);
    }

    public boolean isBiometricCryptoGate() {
        return WRAP_BIOMETRIC.equals(wrapMode());
    }

    public Identity getIdentity() {
        return identity;
    }

    public byte[] getDataKey() {
        return dataKey;
    }

    public boolean isUnlocked() {
        return identity != null && dataKey != null;
    }

    public UnlockResult create() throws Exception {
        Identity id = Identity.generate();
        byte[] dek = KeystoreHelper.randomBytes(32);
        persistKeystore(id.privKey, dek);
        prefs.edit()
                .putBoolean(KEY_READY, true)
                .putBoolean(KEY_PWD_ON, false)
                .putBoolean(KEY_BIO_ON, false)
                .putString(KEY_WRAP, WRAP_KEYSTORE)
                .apply();
        identity = id;
        dataKey = dek;
        return new UnlockResult(id, dek);
    }

    public UnlockResult importPrivHex(String hex) throws Exception {
        Identity id = Identity.fromPrivHex(hex.trim());
        byte[] dek = KeystoreHelper.randomBytes(32);
        persistKeystore(id.privKey, dek);
        prefs.edit()
                .putBoolean(KEY_READY, true)
                .putBoolean(KEY_PWD_ON, false)
                .putBoolean(KEY_BIO_ON, false)
                .putString(KEY_WRAP, WRAP_KEYSTORE)
                .apply();
        identity = id;
        dataKey = dek;
        return new UnlockResult(id, dek);
    }

    /**
     * Unlock when wrap is keystore or password.
     * For biometric crypto gate use {@link #beginBiometricUnlock()} + {@link #completeBiometricUnlock}.
     */
    public UnlockResult unlock(String password) throws Exception {
        if (!hasAccount()) throw new IllegalStateException("Aucun compte");
        String mode = wrapMode();
        if (WRAP_BIOMETRIC.equals(mode)) {
            throw new IllegalStateException("Biométrie requise");
        }
        if (WRAP_PASSWORD.equals(mode)) {
            if (password == null || password.isEmpty()) {
                throw new IllegalArgumentException("Mot de passe requis");
            }
            return unlockPassword(password);
        }
        // legacy keystore (+ optional UI password flag from older builds)
        if (prefs.getBoolean(KEY_PWD_ON, false) && !WRAP_PASSWORD.equals(mode)) {
            // Old builds: password was UI-only. Still verify hash if present, then keystore unwrap.
            if (password == null || password.isEmpty()) {
                throw new IllegalArgumentException("Mot de passe requis");
            }
            verifyLegacyPasswordHash(password);
        }
        byte[] priv = KeystoreHelper.decryptFromBase64(prefs.getString(KEY_ID_BLOB, null));
        byte[] dek = KeystoreHelper.decryptFromBase64(prefs.getString(KEY_DEK_BLOB, null));
        identity = new Identity(priv);
        dataKey = dek;
        return new UnlockResult(identity, dek);
    }

    public Cipher beginBiometricUnlock() throws Exception {
        if (!WRAP_BIOMETRIC.equals(wrapMode())) {
            throw new IllegalStateException("Pas de porte biométrique");
        }
        // Init cipher on identity blob (same key wraps both; we decrypt id first then dek with same auth session — need two ciphers)
        return KeystoreHelper.beginAuthDecrypt(prefs.getString(KEY_ID_BLOB, null));
    }

    /** Complete biometric unlock — decrypts identity with authenticated cipher, then DEK. */
    public UnlockResult completeBiometricUnlock(Cipher idCipher) throws Exception {
        byte[] priv = KeystoreHelper.finishDecrypt(idCipher, prefs.getString(KEY_ID_BLOB, null));
        // Second decrypt still needs auth — use validity: on API with per-use auth, we need second prompt
        // OR encrypt both in one blob. Pack as single blob for biometric mode.
        byte[] packed = KeystoreHelper.decryptFromBase64(
                KeystoreHelper.ALIAS_AUTH, prefs.getString(KEY_DEK_BLOB, null));
        // If second call fails without re-auth, use packed format instead.
        identity = new Identity(priv);
        dataKey = packed;
        return new UnlockResult(identity, dataKey);
    }

    /**
     * Biometric unlock for packed blob format (priv||dek) — preferred.
     */
    public Cipher beginBiometricUnlockPacked() throws Exception {
        if (!WRAP_BIOMETRIC.equals(wrapMode())) {
            throw new IllegalStateException("Pas de porte biométrique");
        }
        String packed = prefs.getString("vault_packed", null);
        if (packed == null) {
            return beginBiometricUnlock();
        }
        return KeystoreHelper.beginAuthDecrypt(packed);
    }

    public UnlockResult completeBiometricUnlockPacked(Cipher cipher) throws Exception {
        String packed = prefs.getString("vault_packed", null);
        if (packed == null) {
            return completeBiometricUnlock(cipher);
        }
        byte[] all = KeystoreHelper.finishDecrypt(cipher, packed);
        if (all.length < 64) throw new IllegalStateException("vault corrompu");
        byte[] priv = Arrays.copyOfRange(all, 0, 32);
        byte[] dek = Arrays.copyOfRange(all, 32, 64);
        Arrays.fill(all, (byte) 0);
        identity = new Identity(priv);
        dataKey = dek;
        return new UnlockResult(identity, dek);
    }

    public void lock() {
        if (identity != null) {
            identity.wipe();
            identity = null;
        }
        AesGcm.wipe(dataKey);
        dataKey = null;
    }

    /**
     * Switch active identity while unlocked (disposable circles).
     * Password wrap: LocalStore holds priv; keystore/biometric blobs are refreshed.
     */
    public void adoptIdentity(Identity next) throws Exception {
        if (!isUnlocked()) throw new IllegalStateException("Verrouillé");
        if (next == null || next.isWiped()) throw new IllegalArgumentException("identité invalide");
        if (identity != null && identity != next) identity.wipe();
        identity = next;
        String mode = wrapMode();
        if (WRAP_KEYSTORE.equals(mode)) {
            persistKeystore(next.privKey, dataKey);
        } else if (WRAP_BIOMETRIC.equals(mode)) {
            enableBiometricCrypto();
        }
        // WRAP_PASSWORD: active priv lives in LocalStore (dek-sealed); vault dek unchanged.
    }

    public UnlockResult importSecret(String secret) throws Exception {
        Identity id = Identity.fromSecret(secret);
        byte[] dek = KeystoreHelper.randomBytes(32);
        persistKeystore(id.privKey, dek);
        prefs.edit()
                .putBoolean(KEY_READY, true)
                .putBoolean(KEY_PWD_ON, false)
                .putBoolean(KEY_BIO_ON, false)
                .putString(KEY_WRAP, WRAP_KEYSTORE)
                .apply();
        identity = id;
        dataKey = dek;
        return new UnlockResult(id, dek);
    }

    public void wipe() {
        lock();
        KeystoreHelper.deleteAuthKey();
        prefs.edit().clear().apply();
    }

    /** Enable password as real crypto gate — re-wraps secrets with PBKDF2 key. */
    public void enablePassword(String password) throws Exception {
        if (!isUnlocked()) throw new IllegalStateException("Verrouillé");
        if (password == null || password.length() < 6) {
            throw new IllegalArgumentException("Mot de passe trop court (6+)");
        }
        byte[] salt = KeystoreHelper.randomBytes(16);
        byte[] key = AesGcm.pbkdf2(password.toCharArray(), salt);
        try {
            String idBlob = AesGcm.encryptBytes(key, identity.privKey);
            String dekBlob = AesGcm.encryptBytes(key, dataKey);
            prefs.edit()
                    .putString(KEY_ID_BLOB, idBlob)
                    .putString(KEY_DEK_BLOB, dekBlob)
                    .putString(KEY_PWD_SALT, Base64.encodeToString(salt, Base64.NO_WRAP))
                    .putBoolean(KEY_PWD_ON, true)
                    .putString(KEY_WRAP, WRAP_PASSWORD)
                    .remove("vault_packed")
                    .apply();
        } finally {
            AesGcm.wipe(key);
        }
    }

    public void disablePassword() throws Exception {
        if (!isUnlocked()) throw new IllegalStateException("Verrouillé");
        if (prefs.getBoolean(KEY_BIO_ON, false)) {
            // Fall back to biometric crypto gate if bio stays on
            enableBiometricCrypto();
            prefs.edit().putBoolean(KEY_PWD_ON, false).remove(KEY_PWD_SALT).apply();
            return;
        }
        persistKeystore(identity.privKey, dataKey);
        prefs.edit()
                .putBoolean(KEY_PWD_ON, false)
                .remove(KEY_PWD_SALT)
                .putString(KEY_WRAP, WRAP_KEYSTORE)
                .remove("vault_packed")
                .apply();
    }

    /**
     * Enable biometric as crypto gate (auth-bound Keystore).
     * If password wrap is active, biometric remains UI-only (password stays the crypto gate).
     */
    public void setBiometricRequired(boolean on) throws Exception {
        if (!isUnlocked()) throw new IllegalStateException("Verrouillé");
        if (!on) {
            prefs.edit().putBoolean(KEY_BIO_ON, false).apply();
            if (WRAP_BIOMETRIC.equals(wrapMode())) {
                persistKeystore(identity.privKey, dataKey);
                prefs.edit()
                        .putString(KEY_WRAP, WRAP_KEYSTORE)
                        .remove("vault_packed")
                        .apply();
                KeystoreHelper.deleteAuthKey();
            }
            return;
        }
        prefs.edit().putBoolean(KEY_BIO_ON, true).apply();
        if (WRAP_PASSWORD.equals(wrapMode())) {
            // Password remains crypto gate; bio is additional UI gate only.
            return;
        }
        enableBiometricCrypto();
    }

    private void enableBiometricCrypto() throws Exception {
        KeystoreHelper.deleteAuthKey();
        KeystoreHelper.ensureAuthKey();
        byte[] packed = new byte[64];
        System.arraycopy(identity.privKey, 0, packed, 0, 32);
        System.arraycopy(dataKey, 0, packed, 32, 32);
        try {
            String enc = KeystoreHelper.encryptToBase64(KeystoreHelper.ALIAS_AUTH, packed);
            prefs.edit()
                    .putString("vault_packed", enc)
                    .putString(KEY_WRAP, WRAP_BIOMETRIC)
                    .putBoolean(KEY_BIO_ON, true)
                    // Keep placeholders so hasAccount() stays true
                    .putString(KEY_ID_BLOB, enc)
                    .putString(KEY_DEK_BLOB, enc)
                    .apply();
        } finally {
            Arrays.fill(packed, (byte) 0);
        }
    }

    private UnlockResult unlockPassword(String password) throws Exception {
        String saltB64 = prefs.getString(KEY_PWD_SALT, null);
        if (saltB64 == null) throw new IllegalStateException("Mot de passe non configuré");
        byte[] salt = Base64.decode(saltB64, Base64.NO_WRAP);
        byte[] key = AesGcm.pbkdf2(password.toCharArray(), salt);
        try {
            byte[] priv = AesGcm.decryptBytes(key, prefs.getString(KEY_ID_BLOB, null));
            byte[] dek = AesGcm.decryptBytes(key, prefs.getString(KEY_DEK_BLOB, null));
            identity = new Identity(priv);
            dataKey = dek;
            return new UnlockResult(identity, dek);
        } catch (Exception e) {
            throw new IllegalArgumentException("Mot de passe incorrect");
        } finally {
            AesGcm.wipe(key);
        }
    }

    private void verifyLegacyPasswordHash(String password) throws Exception {
        String saltB64 = prefs.getString(KEY_PWD_SALT, null);
        String hashB64 = prefs.getString("pwd_hash", null);
        if (saltB64 == null || hashB64 == null) return; // nothing to verify
        byte[] salt = Base64.decode(saltB64, Base64.NO_WRAP);
        byte[] expect = Base64.decode(hashB64, Base64.NO_WRAP);
        byte[] got = AesGcm.pbkdf2(password.toCharArray(), salt);
        boolean ok = AesGcm.constantEquals(expect, got);
        AesGcm.wipe(got);
        if (!ok) throw new IllegalArgumentException("Mot de passe incorrect");
    }

    private void persistKeystore(byte[] priv, byte[] dek) throws Exception {
        KeystoreHelper.ensureLegacyKey();
        prefs.edit()
                .putString(KEY_ID_BLOB, KeystoreHelper.encryptToBase64(KeystoreHelper.ALIAS_LEGACY, priv))
                .putString(KEY_DEK_BLOB, KeystoreHelper.encryptToBase64(KeystoreHelper.ALIAS_LEGACY, dek))
                .apply();
    }
}
