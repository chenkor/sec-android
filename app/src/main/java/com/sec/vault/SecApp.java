package com.sec.vault;

import android.app.Application;

import com.sec.vault.data.LocalStore;
import com.sec.vault.nostr.NostrService;

public class SecApp extends Application {
    private static SecApp instance;
    private LocalStore store;
    private NostrService nostr;

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        store = new LocalStore(this);
        nostr = new NostrService(store);
        nostr.attach(this);
    }

    public static SecApp get() {
        return instance;
    }

    public LocalStore store() {
        return store;
    }

    public NostrService nostr() {
        return nostr;
    }
}
