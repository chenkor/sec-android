package com.sec.vault.crypto;

import android.util.Base64;

import androidx.annotation.Nullable;

import com.sec.vault.data.LocalStore;

import java.util.List;

/** Disposable identities (circles). Each has its own npub and sealed data namespace. */
public final class CircleManager {
    private final Vault vault;
    private final LocalStore store;

    public CircleManager(Vault vault, LocalStore store) {
        this.vault = vault;
        this.store = store;
    }

    /** Prefer LocalStore active priv after unlock (supports circle switches under password wrap). */
    public Identity preferStoreIdentity(Identity vaultIdentity) throws Exception {
        byte[] priv = store.loadActivePriv();
        if (priv != null) {
            try {
                Identity id = new Identity(priv);
                if (vaultIdentity == null
                        || vaultIdentity.isWiped()
                        || !id.pubHex.equalsIgnoreCase(vaultIdentity.pubHex)) {
                    vault.adoptIdentity(id);
                } else {
                    store.bindIdentity(vaultIdentity.pubHex);
                    ensureCircleRecord(vaultIdentity, "Main");
                }
                store.bindIdentity(vault.getIdentity().pubHex);
                store.saveActivePriv(vault.getIdentity().privKey);
                ensureCircleRecord(vault.getIdentity(), null);
                return vault.getIdentity();
            } finally {
                AesGcm.wipe(priv);
            }
        }
        if (vaultIdentity != null) {
            store.bindIdentity(vaultIdentity.pubHex);
            store.saveActivePriv(vaultIdentity.privKey);
            ensureCircleRecord(vaultIdentity, "Main");
        }
        return vault.getIdentity() != null ? vault.getIdentity() : vaultIdentity;
    }

    public Identity createDisposable(String label) throws Exception {
        if (!vault.isUnlocked()) throw new IllegalStateException("Locked");
        Identity current = vault.getIdentity();
        if (current != null && !current.isWiped()) {
            ensureCircleRecord(current, null);
        }
        Identity next = Identity.generate();
        String name = (label == null || label.trim().isEmpty())
                ? ("Account " + shortPub(next.pubHex))
                : label.trim();
        // New accounts never inherit another account's gate. Open straight into the shell.
        LocalStore.Circle created = new LocalStore.Circle();
        created.pubHex = next.pubHex;
        created.npub = next.npub;
        created.label = name;
        created.privB64 = Base64.encodeToString(next.privKey, Base64.NO_WRAP);
        created.createdAt = System.currentTimeMillis();
        created.requireBio = false;
        created.requirePassword = false;
        store.upsertCircle(created);
        vault.adoptIdentity(next);
        store.bindIdentity(next.pubHex);
        store.saveActivePriv(next.privKey);
        return next;
    }

    public Identity switchTo(String pubHex) throws Exception {
        if (!vault.isUnlocked()) throw new IllegalStateException("Locked");
        Identity current = vault.getIdentity();
        if (current != null && !current.isWiped()) {
            if (current.pubHex.equalsIgnoreCase(pubHex)) return current;
            ensureCircleRecord(current, null);
        }
        LocalStore.Circle target = find(pubHex);
        if (target == null || target.privB64 == null) {
            throw new IllegalArgumentException("Circle not found");
        }
        byte[] priv = Base64.decode(target.privB64, Base64.NO_WRAP);
        try {
            Identity next = new Identity(priv);
            vault.adoptIdentity(next);
            store.bindIdentity(next.pubHex);
            store.saveActivePriv(next.privKey);
            return next;
        } finally {
            AesGcm.wipe(priv);
        }
    }

    @Nullable
    public LocalStore.Circle find(String pubHex) {
        if (pubHex == null) return null;
        for (LocalStore.Circle c : store.circles()) {
            if (pubHex.equalsIgnoreCase(c.pubHex)) return c;
        }
        return null;
    }

    @Nullable
    public LocalStore.Circle activeCircle() {
        Identity id = vault.getIdentity();
        return id == null ? null : find(id.pubHex);
    }

    /** True when switching into this account should re-prompt fingerprint/password. */
    public boolean needsReauth(String pubHex) {
        LocalStore.Circle c = find(pubHex);
        return c != null && (c.requireBio || c.requirePassword);
    }

    public void setActiveRequireBio(boolean on) {
        patchActive(c -> c.requireBio = on);
    }

    public void setActiveRequirePassword(boolean on) {
        patchActive(c -> c.requirePassword = on);
    }

    private void patchActive(java.util.function.Consumer<LocalStore.Circle> patch) {
        Identity id = vault.getIdentity();
        if (id == null || id.isWiped()) return;
        ensureCircleRecord(id, null);
        LocalStore.Circle c = find(id.pubHex);
        if (c == null) return;
        patch.accept(c);
        store.upsertCircle(c);
    }

    public void deleteCircle(String pubHex) throws Exception {
        Identity current = vault.getIdentity();
        if (current != null && pubHex != null && pubHex.equalsIgnoreCase(current.pubHex)) {
            throw new IllegalArgumentException("Cannot delete active identity");
        }
        LocalStore.Circle removed = store.removeCircle(pubHex);
        if (removed != null && removed.privB64 != null) {
            byte[] p = Base64.decode(removed.privB64, Base64.NO_WRAP);
            AesGcm.wipe(p);
        }
        if (pubHex != null) store.purgeNamespace(pubHex);
    }

    public List<LocalStore.Circle> list() {
        return store.circles();
    }

    private void ensureCircleRecord(Identity id, String labelOrNull) {
        String label = labelOrNull;
        boolean requireBio = false;
        boolean requirePassword = false;
        for (LocalStore.Circle old : store.circles()) {
            if (id.pubHex.equalsIgnoreCase(old.pubHex)) {
                if (label == null && old.label != null && !old.label.isEmpty()) {
                    label = old.label;
                }
                requireBio = old.requireBio;
                requirePassword = old.requirePassword;
                break;
            }
        }
        if (label == null || label.isEmpty()) {
            label = "Account " + shortPub(id.pubHex);
        }
        LocalStore.Circle c = new LocalStore.Circle();
        c.pubHex = id.pubHex;
        c.npub = id.npub;
        c.label = label;
        c.privB64 = Base64.encodeToString(id.privKey, Base64.NO_WRAP);
        c.createdAt = System.currentTimeMillis();
        c.requireBio = requireBio;
        c.requirePassword = requirePassword;
        store.upsertCircle(c);
    }

    private static String shortPub(String pub) {
        if (pub == null || pub.length() < 12) return "?";
        return pub.substring(0, 8) + "…" + pub.substring(pub.length() - 4);
    }
}
