package com.sec.vault.crypto;

import android.app.KeyguardManager;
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
 *. <li>{@code keystore}. Keystore v1 (device-bound)</li>
 *. <li>{@code password}. PBKDF2-AES-GCM (password required to unwrap)</li>
 *. <li>{@code biometric}. Keystore v2 auth-bound (biometric/credential Cipher)</li>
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

    /** Minimum length for a newly chosen password. Not applied when unlocking. */
    public static final int MIN_PASSWORD = 12;

    public static final class UnlockResult {
        public final Identity identity;
        public final byte[] dataKey;

        public UnlockResult(Identity identity, byte[] dataKey) {
            this.identity = identity;
            this.dataKey = dataKey;
        }
    }

    private final SharedPreferences prefs;
    private final Context appContext;
    private Identity identity;
    private byte[] dataKey;

    public Vault(Context context) throws Exception {
        appContext = context.getApplicationContext();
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
        return adopt(Identity.generate());
    }

    public UnlockResult importPrivHex(String hex) throws Exception {
        return adopt(Identity.fromPrivHex(hex.trim()));
    }

    /** Persist a brand-new identity under the strongest wrap the device supports. */
    private UnlockResult adopt(Identity id) throws Exception {
        byte[] dek = KeystoreHelper.randomBytes(32);
        String mode = persistDefault(id.privKey, dek);
        prefs.edit()
               .putBoolean(KEY_READY, true)
               .putBoolean(KEY_PWD_ON, false)
               .putBoolean(KEY_BIO_ON, WRAP_BIOMETRIC.equals(mode))
               .putString(KEY_WRAP, mode)
               .apply();
        identity = id;
        dataKey = dek;
        return new UnlockResult(id, dek);
    }

    /** True when the device has a PIN, pattern or password configured. */
    private boolean deviceSecure() {
        try {
            KeyguardManager km =
                    (KeyguardManager) appContext.getSystemService(Context.KEYGUARD_SERVICE);
            return km != null && km.isDeviceSecure();
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Choose the default wrap for a new vault.
     *
     * A keystore key without {@code setUserAuthenticationRequired} can be used by
     * anything running as this app, so the vault opens with no user present.
     * Prefer the auth-bound key (biometric or device credential) whenever the
     * device has a secure lock screen, and record which mode we ended up with.
     */
    private String persistDefault(byte[] priv, byte[] dek) throws Exception {
        if (deviceSecure()) {
            try {
                persistAuthPacked(priv, dek);
                return WRAP_BIOMETRIC;
            } catch (Exception e) {
                // Some vendors advertise a secure lock screen but still reject
                // auth-bound keys. Fall back rather than block vault creation.
                KeystoreHelper.deleteAuthKey();
            }
        }
        persistKeystore(priv, dek);
        return WRAP_KEYSTORE;
    }

    /**
     * Unlock when wrap is keystore or password.
     * For biometric crypto gate use {@link #beginBiometricUnlock()} + {@link #completeBiometricUnlock}.
     */
    public UnlockResult unlock(String password) throws Exception {
        if (!hasAccount()) throw new IllegalStateException("No account");
        String mode = wrapMode();
        if (WRAP_BIOMETRIC.equals(mode)) {
            throw new IllegalStateException("Biometrics required");
        }
        if (WRAP_PASSWORD.equals(mode)) {
            if (password == null || password.isEmpty()) {
                throw new IllegalArgumentException("Password required");
            }
            return unlockPassword(password);
        }
        // legacy keystore (+ optional UI password flag from older builds)
        if (prefs.getBoolean(KEY_PWD_ON, false) && !WRAP_PASSWORD.equals(mode)) {
            // Old builds: password was UI-only. Still verify hash if present, then keystore unwrap.
            if (password == null || password.isEmpty()) {
                throw new IllegalArgumentException("Password required");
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
            throw new IllegalStateException("No biometric gate");
        }
        // Init cipher on identity blob (same key wraps both; we decrypt id first then dek with same auth session. Need two ciphers)
        return KeystoreHelper.beginAuthDecrypt(prefs.getString(KEY_ID_BLOB, null));
    }

    /** Complete biometric unlock. Decrypts identity with authenticated cipher, then DEK. */
    public UnlockResult completeBiometricUnlock(Cipher idCipher) throws Exception {
        byte[] priv = KeystoreHelper.finishDecrypt(idCipher, prefs.getString(KEY_ID_BLOB, null));
        // Second decrypt still needs auth. Use validity: on API with per-use auth, we need second prompt
        // OR encrypt both in one blob. Pack as single blob for biometric mode.
        byte[] packed = KeystoreHelper.decryptFromBase64(
                KeystoreHelper.ALIAS_AUTH, prefs.getString(KEY_DEK_BLOB, null));
        // If second call fails without re-auth, use packed format instead.
        identity = new Identity(priv);
        dataKey = packed;
        return new UnlockResult(identity, dataKey);
    }

    /**
     * Biometric unlock for packed blob format (priv||dek). Preferred.
     */
    public Cipher beginBiometricUnlockPacked() throws Exception {
        if (!WRAP_BIOMETRIC.equals(wrapMode())) {
            throw new IllegalStateException("No biometric gate");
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
     * Keystore wrap: refresh the device-bound blobs.
     * Password / biometric wrap: active priv lives in LocalStore (dek-sealed).
     * Never re-encrypt auth-bound blobs here. That needs a BiometricPrompt Cipher.
     * Never wipe the previous Identity here. Network/UI may still hold it until stop().
     */
    public void adoptIdentity(Identity next) throws Exception {
        if (!isUnlocked()) throw new IllegalStateException("Locked");
        if (next == null || next.isWiped()) throw new IllegalArgumentException("invalid identity");
        String mode = wrapMode();
        if (WRAP_KEYSTORE.equals(mode)) {
            persistKeystore(next.privKey, dataKey);
        }
        identity = next;
    }

    public UnlockResult importSecret(String secret) throws Exception {
        return adopt(Identity.fromSecret(secret));
    }

    public void wipe() {
        lock();
        KeystoreHelper.deleteAllVaultKeys();
        prefs.edit().clear().apply();
    }

    /**
     * True when the vault is still opened by the device-bound keystore key alone.
     *
     * This also covers accounts with {@code pwd_on} set by older builds, where the
     * password was a UI check only: those blobs decrypt without it, so they need
     * migrating to a real crypto gate just as much as accounts with no password.
     */
    public boolean needsPasswordMigrate() {
        return hasAccount() && WRAP_KEYSTORE.equals(wrapMode());
    }

    /** True when a legacy UI-only password is set but cannot even be verified. */
    public boolean hasUnverifiablePassword() {
        return hasAccount()
                && WRAP_KEYSTORE.equals(wrapMode())
                && prefs.getBoolean(KEY_PWD_ON, false)
                && prefs.getString("pwd_hash", null) == null;
    }

    public boolean hasDuress() {
        return prefs.contains("duress_hash") && prefs.contains("duress_salt");
    }

    public void setDuressPassword(String password) throws Exception {
        if (!isUnlocked()) throw new IllegalStateException("Locked");
        if (password == null || password.length() < MIN_PASSWORD) {
            throw new IllegalArgumentException("Duress password too short (" + MIN_PASSWORD + "+)");
        }
        byte[] salt = KeystoreHelper.randomBytes(16);
        byte[] hash = AesGcm.pbkdf2(("duress:" + password).toCharArray(), salt);
        try {
            prefs.edit()
                   .putString("duress_salt", Base64.encodeToString(salt, Base64.NO_WRAP))
                   .putString("duress_hash", Base64.encodeToString(hash, Base64.NO_WRAP))
                   .apply();
        } finally {
            AesGcm.wipe(hash);
        }
    }

    public void clearDuressPassword() {
        prefs.edit().remove("duress_salt").remove("duress_hash").apply();
    }

    /** Returns true if password matches duress (caller should wipe). */
    public boolean matchesDuress(String password) {
        if (password == null || !hasDuress()) return false;
        try {
            byte[] salt = Base64.decode(prefs.getString("duress_salt", ""), Base64.NO_WRAP);
            byte[] expect = Base64.decode(prefs.getString("duress_hash", ""), Base64.NO_WRAP);
            byte[] got = AesGcm.pbkdf2(("duress:" + password).toCharArray(), salt);
            boolean ok = AesGcm.constantEquals(expect, got);
            AesGcm.wipe(got);
            return ok;
        } catch (Exception e) {
            return false;
        }
    }

    /** Enable password as real crypto gate. Re-wraps secrets with PBKDF2 key. */
    public void enablePassword(String password) throws Exception {
        if (!isUnlocked()) throw new IllegalStateException("Locked");
        if (password == null || password.length() < MIN_PASSWORD) {
            throw new IllegalArgumentException("Password too short (" + MIN_PASSWORD + "+)");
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
        if (!isUnlocked()) throw new IllegalStateException("Locked");
        // Dropping the password gate always lands on the device-bound keystore wrap.
        // Re-enabling a biometric crypto gate needs a BiometricPrompt (see beginBiometricEnable).
        persistKeystore(identity.privKey, dataKey);
        prefs.edit()
               .putBoolean(KEY_PWD_ON, false)
               .remove(KEY_PWD_SALT)
               .putString(KEY_WRAP, WRAP_KEYSTORE)
               .remove("vault_packed")
               .apply();
    }

    /**
     * Disable biometric, or enable it as a UI-only gate when password wrap is active.
     * Enabling the biometric crypto gate requires {@link #beginBiometricEnable()} +
     * {@link #completeBiometricEnable(Cipher)} via BiometricPrompt.
     */
    public void setBiometricRequired(boolean on) throws Exception {
        if (!isUnlocked()) throw new IllegalStateException("Locked");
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
        if (WRAP_PASSWORD.equals(wrapMode())) {
            // Password remains crypto gate; bio is additional UI gate only.
            prefs.edit().putBoolean(KEY_BIO_ON, true).apply();
            return;
        }
        if (WRAP_BIOMETRIC.equals(wrapMode())) {
            prefs.edit().putBoolean(KEY_BIO_ON, true).apply();
            return;
        }
        throw new IllegalStateException("Confirm fingerprint to enable Keystore gate");
    }

    /** True when enabling fingerprint must go through BiometricPrompt (crypto gate). */
    public boolean needsBiometricCryptoEnable() {
        return isUnlocked()
                && !WRAP_PASSWORD.equals(wrapMode())
                && !WRAP_BIOMETRIC.equals(wrapMode());
    }

    /**
     * Start enabling the biometric crypto gate. Pass the Cipher to BiometricPrompt,
     * then {@link #completeBiometricEnable(Cipher)}.
     */
    public Cipher beginBiometricEnable() throws Exception {
        if (!isUnlocked()) throw new IllegalStateException("Locked");
        if (WRAP_PASSWORD.equals(wrapMode())) {
            throw new IllegalStateException("Password remains the crypto gate");
        }
        KeystoreHelper.deleteAuthKey();
        return KeystoreHelper.beginAuthEncrypt();
    }

    /** Finish enabling biometric crypto gate after BiometricPrompt success. */
    public void completeBiometricEnable(Cipher cipher) throws Exception {
        if (!isUnlocked()) throw new IllegalStateException("Locked");
        if (cipher == null) throw new IllegalStateException("Missing cipher");
        byte[] packed = new byte[64];
        System.arraycopy(identity.privKey, 0, packed, 0, 32);
        System.arraycopy(dataKey, 0, packed, 32, 32);
        try {
            String enc = KeystoreHelper.finishEncrypt(cipher, packed);
            prefs.edit()
                   .putString("vault_packed", enc)
                   .putString(KEY_ID_BLOB, enc)
                   .putString(KEY_DEK_BLOB, enc)
                   .putString(KEY_WRAP, WRAP_BIOMETRIC)
                   .putBoolean(KEY_BIO_ON, true)
                   .apply();
        } finally {
            Arrays.fill(packed, (byte) 0);
        }
    }

    /** Wrap priv||dek under the auth-bound keystore key (no prompt. Create fallback only). */
    private void persistAuthPacked(byte[] priv, byte[] dek) throws Exception {
        KeystoreHelper.deleteAuthKey();
        KeystoreHelper.ensureAuthKey();
        byte[] packed = new byte[64];
        System.arraycopy(priv, 0, packed, 0, 32);
        System.arraycopy(dek, 0, packed, 32, 32);
        try {
            // May throw UserNotAuthenticatedException on strict devices; callers fall back.
            String enc = KeystoreHelper.encryptToBase64(KeystoreHelper.ALIAS_AUTH, packed);
            prefs.edit()
                   .putString("vault_packed", enc)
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
        if (saltB64 == null) throw new IllegalStateException("Password not configured");
        byte[] salt = Base64.decode(saltB64, Base64.NO_WRAP);
        byte[] key = AesGcm.pbkdf2(password.toCharArray(), salt);
        try {
            byte[] priv = AesGcm.decryptBytes(key, prefs.getString(KEY_ID_BLOB, null));
            byte[] dek = AesGcm.decryptBytes(key, prefs.getString(KEY_DEK_BLOB, null));
            identity = new Identity(priv);
            dataKey = dek;
            return new UnlockResult(identity, dek);
        } catch (Exception e) {
            throw new IllegalArgumentException("Incorrect password");
        } finally {
            AesGcm.wipe(key);
        }
    }

    private void verifyLegacyPasswordHash(String password) throws Exception {
        String saltB64 = prefs.getString(KEY_PWD_SALT, null);
        String hashB64 = prefs.getString("pwd_hash", null);
        // Older builds sometimes set pwd_on without persisting a verifier. There is
        // nothing to check against, and the blobs are keystore-wrapped anyway, so
        // the account is surfaced by needsPasswordMigrate() instead of failing here.
        if (saltB64 == null || hashB64 == null) return;
        byte[] salt = Base64.decode(saltB64, Base64.NO_WRAP);
        byte[] expect = Base64.decode(hashB64, Base64.NO_WRAP);
        byte[] got = AesGcm.pbkdf2(password.toCharArray(), salt);
        boolean ok = AesGcm.constantEquals(expect, got);
        AesGcm.wipe(got);
        if (!ok) throw new IllegalArgumentException("Incorrect password");
    }

    private void persistKeystore(byte[] priv, byte[] dek) throws Exception {
        KeystoreHelper.ensureLegacyKey();
        prefs.edit()
               .putString(KEY_ID_BLOB, KeystoreHelper.encryptToBase64(KeystoreHelper.ALIAS_LEGACY, priv))
               .putString(KEY_DEK_BLOB, KeystoreHelper.encryptToBase64(KeystoreHelper.ALIAS_LEGACY, dek))
               .apply();
    }
}
