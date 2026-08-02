package com.sec.vault.ui;

import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.WindowManager;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import androidx.fragment.app.Fragment;

import com.sec.vault.R;
import com.sec.vault.SecApp;
import com.sec.vault.crypto.CircleManager;
import com.sec.vault.crypto.SecureClipboard;
import com.sec.vault.crypto.Vault;
import com.sec.vault.net.BtPermissions;
import com.sec.vault.nostr.NostrService;

public class MainActivity extends AppCompatActivity {
    private Vault vault;
    private CircleManager circles;
    private String openThreadPeer;
    private final Handler lockHandler = new Handler(Looper.getMainLooper());
    private long backgroundedAt;
    /** Avoid looping the system "make visible for 300s" dialog. */
    private boolean btDiscoverableAsked;
    private boolean btPermsAsked;
    private final Runnable autoLockRunnable = () -> {
        if (vault != null && vault.isUnlocked()) {
            lockEverything();
            Toast.makeText(this, "Verrouillage auto", Toast.LENGTH_SHORT).show();
        }
    };

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // Block screenshots / recents thumbnails of unlocked content.
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        getWindow().setStatusBarColor(Color.TRANSPARENT);
        getWindow().setNavigationBarColor(getColor(R.color.bg));
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        WindowInsetsControllerCompat bars = WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView());
        bars.setAppearanceLightStatusBars(false);
        bars.setAppearanceLightNavigationBars(false);

        setContentView(R.layout.activity_main);
        View root = findViewById(R.id.root);
        ViewCompat.setOnApplyWindowInsetsListener(root, (v, insets) -> {
            Insets sys = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            v.setPadding(sys.left, sys.top, sys.right, sys.bottom);
            return new WindowInsetsCompat.Builder(insets)
                    .setInsets(WindowInsetsCompat.Type.systemBars(), Insets.NONE)
                    .build();
        });

        try {
            vault = new Vault(this);
            circles = new CircleManager(vault, SecApp.get().store());
        } catch (Exception e) {
            Toast.makeText(this, "Vault error: " + e.getMessage(), Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        if (vault.isUnlocked()) {
            vault.lock();
            SecApp.get().store().lock();
            SecApp.get().nostr().stop();
        }

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                Fragment f = getSupportFragmentManager().findFragmentById(R.id.root);
                if (f instanceof ShellFragment && ((ShellFragment) f).goBack()) {
                    return;
                }
                if (f instanceof ShellFragment) {
                    moveTaskToBack(true);
                    return;
                }
                finish();
            }
        });

        showGate();
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (vault != null && vault.isUnlocked()) {
            backgroundedAt = System.currentTimeMillis();
            int sec = SecApp.get().store().autoLockSeconds();
            lockHandler.removeCallbacks(autoLockRunnable);
            lockHandler.postDelayed(autoLockRunnable, Math.max(0, sec) * 1000L);
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        lockHandler.removeCallbacks(autoLockRunnable);
        if (vault != null && vault.isUnlocked() && backgroundedAt > 0) {
            long elapsed = System.currentTimeMillis() - backgroundedAt;
            int sec = SecApp.get().store().autoLockSeconds();
            if (elapsed >= sec * 1000L) {
                lockEverything();
                Toast.makeText(this, "Verrouillage auto", Toast.LENGTH_SHORT).show();
            }
        }
        backgroundedAt = 0;
    }

    @Override
    protected void onDestroy() {
        lockHandler.removeCallbacks(autoLockRunnable);
        SecureClipboard.clearNow(this);
        super.onDestroy();
    }

    public Vault vault() {
        return vault;
    }

    public CircleManager circles() {
        return circles;
    }

    public NostrService nostr() {
        return SecApp.get().nostr();
    }

    public void showGate() {
        replace(new GateFragment(), false);
    }

    public void showShell() {
        replace(new ShellFragment(), true);
    }

    public void openThread(String peerHex) {
        openThreadPeer = peerHex;
        Fragment f = getSupportFragmentManager().findFragmentById(R.id.root);
        if (f instanceof ShellFragment) {
            ((ShellFragment) f).showThread(peerHex);
        }
    }

    public String consumeThreadPeer() {
        String p = openThreadPeer;
        openThreadPeer = null;
        return p;
    }

    public void lockEverything() {
        lockHandler.removeCallbacks(autoLockRunnable);
        SecureClipboard.clearNow(this);
        btDiscoverableAsked = false;
        btPermsAsked = false;
        nostr().stop();
        SecApp.get().store().lock();
        vault.lock();
        showGate();
    }

    /** Restart network after circle switch / identity change. */
    public void restartSession() {
        try {
            nostr().stop();
            if (vault.getIdentity() != null) {
                nostr().start(vault.getIdentity());
            }
            showShell();
        } catch (Exception e) {
            Toast.makeText(this, e.getMessage(), Toast.LENGTH_SHORT).show();
            lockEverything();
        }
    }

    /**
     * Start BT mesh. Discoverable dialog is shown at most once per offline session
     * (otherwise onResume ↔ dialog creates an infinite loop).
     */
    public void setupBluetoothP2p() {
        if (!vault.isUnlocked() || !nostr().isBluetoothMode()) return;

        // Mesh already up — never re-prompt.
        if (nostr().isBluetoothMeshRunning()) return;

        BtPermissions.ensureAdapterOn(this);
        if (!BtPermissions.hasAll(this)) {
            if (!btPermsAsked) {
                btPermsAsked = true;
                BtPermissions.request(this);
            }
            return;
        }

        if (!btDiscoverableAsked) {
            btDiscoverableAsked = true;
            BtPermissions.requestDiscoverable(this, 300);
            // Mesh starts in onActivityResult (accept or decline).
            return;
        }

        nostr().startBluetoothMeshNow();
    }

    /** Soft start from onResume — never opens system dialogs again. */
    public void ensureBluetoothMeshQuiet() {
        if (!vault.isUnlocked() || !nostr().isBluetoothMode()) return;
        if (nostr().isBluetoothMeshRunning()) return;
        if (!BtPermissions.hasAll(this)) return;
        nostr().startBluetoothMeshNow();
    }

    public void resetBtPromptFlags() {
        btDiscoverableAsked = false;
        btPermsAsked = false;
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions,
                                           @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != BtPermissions.REQ_BT) return;
        boolean ok = grantResults.length > 0;
        for (int r : grantResults) {
            if (r != PackageManager.PERMISSION_GRANTED) ok = false;
        }
        if (ok) {
            if (!btDiscoverableAsked) {
                btDiscoverableAsked = true;
                BtPermissions.requestDiscoverable(this, 300);
            } else {
                nostr().startBluetoothMeshNow();
            }
        } else {
            Toast.makeText(this, "Bluetooth refusé — P2P local impossible", Toast.LENGTH_LONG).show();
        }
    }

    @Override
    @SuppressWarnings("deprecation")
    protected void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == BtPermissions.REQ_DISCOVERABLE) {
            // Accept or decline — start server either way (no second prompt).
            nostr().startBluetoothMeshNow();
        }
    }

    private void replace(Fragment fragment, boolean forward) {
        var tx = getSupportFragmentManager().beginTransaction();
        if (forward) Motion.withSlideForward(tx);
        else Motion.withSlideRight(tx);
        tx.replace(R.id.root, fragment).commit();
    }
}
