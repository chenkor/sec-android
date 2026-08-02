package com.sec.vault.crypto;

import android.util.Base64;

import com.sec.vault.data.LocalStore;

import java.util.List;

/** Disposable identities (circles) — each has its own npub and sealed data namespace. */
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
                    ensureCircleRecord(vaultIdentity, "Principal");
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
            ensureCircleRecord(vaultIdentity, "Principal");
        }
        return vault.getIdentity() != null ? vault.getIdentity() : vaultIdentity;
    }

    public Identity createDisposable(String label) throws Exception {
        if (!vault.isUnlocked()) throw new IllegalStateException("Verrouillé");
        Identity current = vault.getIdentity();
        if (current != null && !current.isWiped()) {
            ensureCircleRecord(current, null);
        }
        Identity next = Identity.generate();
        String name = (label == null || label.trim().isEmpty())
                ? ("Cercle " + shortPub(next.pubHex))
                : label.trim();
        ensureCircleRecord(next, name);
        vault.adoptIdentity(next);
        store.bindIdentity(next.pubHex);
        store.saveActivePriv(next.privKey);
        return next;
    }

    public Identity switchTo(String pubHex) throws Exception {
        if (!vault.isUnlocked()) throw new IllegalStateException("Verrouillé");
        Identity current = vault.getIdentity();
        if (current != null && !current.isWiped()) {
            if (current.pubHex.equalsIgnoreCase(pubHex)) return current;
            ensureCircleRecord(current, null);
        }
        LocalStore.Circle target = null;
        for (LocalStore.Circle c : store.circles()) {
            if (pubHex != null && pubHex.equalsIgnoreCase(c.pubHex)) {
                target = c;
                break;
            }
        }
        if (target == null || target.privB64 == null) {
            throw new IllegalArgumentException("Cercle introuvable");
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

    public void deleteCircle(String pubHex) throws Exception {
        Identity current = vault.getIdentity();
        if (current != null && pubHex != null && pubHex.equalsIgnoreCase(current.pubHex)) {
            throw new IllegalArgumentException("Impossible de supprimer l’identité active");
        }
        LocalStore.Circle removed = store.removeCircle(pubHex);
        if (removed != null && removed.privB64 != null) {
            byte[] p = Base64.decode(removed.privB64, Base64.NO_WRAP);
            AesGcm.wipe(p);
        }
    }

    public List<LocalStore.Circle> list() {
        return store.circles();
    }

    private void ensureCircleRecord(Identity id, String labelOrNull) {
        String label = labelOrNull;
        for (LocalStore.Circle old : store.circles()) {
            if (id.pubHex.equalsIgnoreCase(old.pubHex)) {
                if (label == null && old.label != null && !old.label.isEmpty()) {
                    label = old.label;
                }
                break;
            }
        }
        if (label == null || label.isEmpty()) {
            label = "Cercle " + shortPub(id.pubHex);
        }
        LocalStore.Circle c = new LocalStore.Circle();
        c.pubHex = id.pubHex;
        c.npub = id.npub;
        c.label = label;
        c.privB64 = Base64.encodeToString(id.privKey, Base64.NO_WRAP);
        c.createdAt = System.currentTimeMillis();
        store.upsertCircle(c);
    }

    private static String shortPub(String pub) {
        if (pub == null || pub.length() < 12) return "?";
        return pub.substring(0, 8) + "…" + pub.substring(pub.length() - 4);
    }
}
