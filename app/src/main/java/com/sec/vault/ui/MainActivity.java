package com.sec.vault.ui;

import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.MotionEvent;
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
import com.sec.vault.crypto.Identity;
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
    /** Set when the user just locked on purpose, so the gate can't reopen under them. */
    private boolean gateHeldClosed;
    /** Avoid looping the system "make visible for 300s" dialog. */
    private boolean btDiscoverableAsked;
    private boolean btPermsAsked;
    private final Runnable autoLockRunnable = () -> {
        if (vault != null && vault.isUnlocked()) {
            lockEverything();
            if (!SecApp.get().store().stealthQuiet()) {
                Toast.makeText(this, "Auto-lock", Toast.LENGTH_SHORT).show();
            }
        }
    };
    private final Runnable idleLockRunnable = () -> {
        if (vault != null && vault.isUnlocked()) {
            lockEverything();
            if (!SecApp.get().store().stealthQuiet()) {
                Toast.makeText(this, "Auto-lock", Toast.LENGTH_SHORT).show();
            }
        }
    };

    /** Reset foreground idle timer while unlocked. */
    public void bumpIdleLock() {
        lockHandler.removeCallbacks(idleLockRunnable);
        if (vault == null || !vault.isUnlocked()) return;
        int sec = SecApp.get().store().autoLockSeconds();
        if (sec <= 0) return;
        lockHandler.postDelayed(idleLockRunnable, sec * 1000L);
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        if (ev.getAction() == MotionEvent.ACTION_DOWN
                || ev.getAction() == MotionEvent.ACTION_MOVE) {
            bumpIdleLock();
        }
        return super.dispatchTouchEvent(ev);
    }

    /**
     * Touches inside dialogs and bottom sheets never reach dispatchTouchEvent, so
     * without this the idle timer fires in the middle of e.g. The accounts sheet.
     */
    @Override
    public void onUserInteraction() {
        super.onUserInteraction();
        bumpIdleLock();
    }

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
                if (f instanceof ShellFragment) {
                    if (((ShellFragment) f).goBack()) return;
                    confirmLeaveApp();
                    return;
                }
                // Gate / lock screen: park in recents, never finish the process.
                moveTaskToBack(true);
            }
        });

        showGate();
    }

    /** Second back from home. Confirm before leaving the foreground. */
    private void confirmLeaveApp() {
        getSupportFragmentManager().setFragmentResultListener(
                ConfirmSheetFragment.REQUEST_KEY, this, (key, result) -> {
                    if (!"leave_app".equals(result.getString(ConfirmSheetFragment.RESULT_TAG))) return;
                    if (!result.getBoolean(ConfirmSheetFragment.RESULT_CONFIRMED)) return;
                    moveTaskToBack(true);
                });
        ConfirmSheetFragment.newInstance(
                "leave_app",
                getString(R.string.leave_app_title),
                getString(R.string.leave_app_msg),
                getString(R.string.leave_app),
                false
        ).show(getSupportFragmentManager(), "leave_app");
    }

    @Override
    protected void onStop() {
        super.onStop();
        int sec = SecApp.get().store().autoLockSeconds();
        if (sec > 0 && vault != null && vault.isUnlocked()) {
            backgroundedAt = System.currentTimeMillis();
            lockHandler.removeCallbacks(autoLockRunnable);
            lockHandler.postDelayed(autoLockRunnable, sec * 1000L);
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        gateHeldClosed = false;
        lockHandler.removeCallbacks(autoLockRunnable);
        int sec = SecApp.get().store().autoLockSeconds();
        if (sec > 0 && vault != null && vault.isUnlocked() && backgroundedAt > 0) {
            long elapsed = System.currentTimeMillis() - backgroundedAt;
            if (elapsed >= sec * 1000L) {
                lockEverything();
                if (!SecApp.get().store().stealthQuiet()) {
                    Toast.makeText(this, "Auto-lock", Toast.LENGTH_SHORT).show();
                }
            }
        }
        backgroundedAt = 0;
    }

    @Override
    protected void onDestroy() {
        lockHandler.removeCallbacks(autoLockRunnable);
        lockHandler.removeCallbacks(idleLockRunnable);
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

    /** False right after a deliberate lock, and after a failed entry, to avoid an unlock loop. */
    public boolean gateMayAutoUnlock() {
        return !gateHeldClosed;
    }

    public void showShell() {
        replace(new ShellFragment(), true);
        bumpIdleLock();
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
        sealSession(true);
    }

    /**
     * After create: always stay unlocked in the shell.
     * After switch: re-auth only if the <em>target</em> account has fingerprint/password
     * enabled. Never because a different account did.
     */
    public void activateSwitchedAccount(boolean allowReauth) {
        if (vault == null || !vault.isUnlocked()) {
            sealSession(false);
            return;
        }
        if (allowReauth) {
            Identity id = vault.getIdentity();
            if (id != null && circles != null && circles.needsReauth(id.pubHex)) {
                sealSession(false);
                return;
            }
        }
        restartSession();
    }

    /** Lock secrets and show the gate. {@code holdClosed} blocks auto fingerprint raise. */
    private void sealSession(boolean holdClosed) {
        lockHandler.removeCallbacks(autoLockRunnable);
        lockHandler.removeCallbacks(idleLockRunnable);
        SecureClipboard.clearNow(this);
        btDiscoverableAsked = false;
        btPermsAsked = false;
        try {
            nostr().stop();
        } catch (Exception ignored) {
        }
        com.sec.vault.net.VoiceIo.wipeOpenCache(this);
        BubbleUi.clearCache();
        try {
            SecApp.get().store().lock();
        } catch (Exception ignored) {
        }
        if (vault != null) vault.lock();
        gateHeldClosed = holdClosed;
        showGate();
    }

    /** Irreversible destroy. Vault, sealed cache, voice files, keystore aliases. */
    public static void panicWipe(MainActivity act) {
        if (act == null) return;
        try {
            act.nostr().stop();
            com.sec.vault.net.VoiceIo.wipeOpenCache(act);
            java.io.File voice = com.sec.vault.net.VoiceIo.voiceDir(act);
            if (voice.exists()) {
                java.io.File[] files = voice.listFiles();
                if (files != null) {
                    for (java.io.File f : files) //noinspection ResultOfMethodCallIgnored
                        f.delete();
                }
                //noinspection ResultOfMethodCallIgnored
                voice.delete();
            }
            SecApp.get().store().clearAll();
            if (act.vault != null) act.vault.wipe();
        } catch (Exception ignored) {
        }
        try {
            act.finishAffinity();
        } catch (Exception ignored) {
        }
    }

    /** Restart network after circle switch / identity change. Stay unlocked. */
    public void restartSession() {
        if (vault == null || !vault.isUnlocked()) {
            // Already sealed; show gate so the user can unlock. Do not finish the app.
            sealSession(false);
            return;
        }
        try {
            BubbleUi.clearCache();
            // Do NOT nostr().stop() here. That kills embedded Tor and a follow-up
            // start() aborts the process (libtor hs_circuitmap_init / SIGABRT).
            if (vault.getIdentity() != null) {
                nostr().switchIdentity(vault.getIdentity());
            }
        } catch (Exception e) {
            // Vault is still open. Never bounce to the gate for a network failure.
            Toast.makeText(this,
                    e.getMessage() == null ? "Network error" : e.getMessage(),
                    Toast.LENGTH_SHORT).show();
        }
        // Never replace the shell while account sheets may still be tearing down. 
        // that was crashing the process on create/switch. Refresh in place instead.
        Fragment f = getSupportFragmentManager().findFragmentById(R.id.root);
        if (f instanceof ShellFragment && f.isAdded()) {
            ((ShellFragment) f).onAccountChanged();
            return;
        }
        showShell();
    }

    /**
     * Start BT mesh. Discoverable dialog is shown at most once per offline session
     * (otherwise onResume ↔ dialog creates an infinite loop).
     */
    public void setupBluetoothP2p() {
        if (!vault.isUnlocked() || !nostr().isBluetoothMode()) return;

        // Mesh already up. Never re-prompt.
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

    /** Soft start from onResume. Never opens system dialogs again. */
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
            Toast.makeText(this, "Bluetooth denied. Local P2P unavailable", Toast.LENGTH_LONG).show();
        }
    }

    @Override
    @SuppressWarnings("deprecation")
    protected void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == BtPermissions.REQ_DISCOVERABLE) {
            // Accept or decline. Start server either way (no second prompt).
            nostr().startBluetoothMeshNow();
        }
    }

    private void replace(Fragment fragment, boolean forward) {
        if (isFinishing() || isDestroyed()) return;
        var tx = getSupportFragmentManager().beginTransaction();
        if (forward) Motion.withSlideForward(tx);
        else Motion.withSlideRight(tx);
        // Account switch dismisses a sheet then rebuilds the shell. Allow state loss
        // so a mid-transition replace can't kill the activity.
        tx.replace(R.id.root, fragment).commitAllowingStateLoss();
    }
}
