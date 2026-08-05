package com.sec.vault.net;

import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.ServiceConnection;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;

import androidx.localbroadcastmanager.content.LocalBroadcastManager;

import org.torproject.jni.TorService;

/**
 * In-process Tor via Guardian Project {@link TorService} (libtor.so in the APK).
 * No Orbot required. Prefer the HTTP tunnel port for OkHttp WebSockets.
 */
public final class EmbeddedTor {
    private static final String TAG = "EmbeddedTor";

    /**
     * Tor connection state and local port numbers are linkable metadata, and on
     * older Android releases logcat is readable beyond this app. Log only in debug.
     */
    private static void dbg(String msg) {
        if (com.sec.vault.BuildConfig.DEBUG) Log.i(TAG, msg);
    }

    private static void dbgWarn(String msg) {
        if (com.sec.vault.BuildConfig.DEBUG) Log.w(TAG, msg);
    }

    private static void dbgErr(String msg, Throwable t) {
        if (com.sec.vault.BuildConfig.DEBUG) Log.e(TAG, msg, t);
    }

    public interface Listener {
        void onBootstrap(String status);

        /** Tor is up. Use httpPort for OkHttp (HTTP CONNECT). SocksPort as fallback. */
        void onReady(int httpPort, int socksPort);

        void onOff();

        void onError(String message);
    }

    private final Context app;
    private final Handler main = new Handler(Looper.getMainLooper());
    private Listener listener;
    private ServiceConnection connection;
    private TorService service;
    private BroadcastReceiver statusReceiver;
    private boolean bound;
    private boolean ready;
    private int httpPort;
    private int socksPort;
    private String status = TorService.STATUS_OFF;

    public EmbeddedTor(Context context) {
        this.app = context.getApplicationContext();
    }

    public synchronized boolean isReady() {
        return ready && httpPort > 0;
    }

    public synchronized int httpPort() {
        return httpPort;
    }

    public synchronized int socksPort() {
        return socksPort;
    }

    public synchronized String status() {
        return status;
    }

    public synchronized void start(Listener listener) {
        this.listener = listener;
        if (ready && httpPort > 0) {
            Listener l = listener;
            int http = httpPort;
            int socks = socksPort;
            main.post(() -> {
                if (l != null) l.onReady(http, socks);
            });
            return;
        }
        ensureReceiver();
        if (bound) {
            tryPublishPorts();
            return;
        }
        if (listener != null) listener.onBootstrap(TorService.STATUS_STARTING);
        connection = new ServiceConnection() {
            @Override
            public void onServiceConnected(ComponentName name, IBinder binder) {
                service = ((TorService.LocalBinder) binder).getService();
                bound = true;
                dbg("TorService connected");
                tryPublishPorts();
            }

            @Override
            public void onServiceDisconnected(ComponentName name) {
                dbgWarn("TorService disconnected");
                service = null;
                bound = false;
                markOff();
            }
        };
        Intent i = new Intent(app, TorService.class);
        try {
            boolean ok = app.bindService(i, connection, Context.BIND_AUTO_CREATE);
            if (!ok) {
                Listener l = listener;
                main.post(() -> {
                    if (l != null) l.onError("Could not start built-in Tor");
                });
            }
        } catch (Exception e) {
            dbgErr("bind failed", e);
            Listener l = listener;
            main.post(() -> {
                if (l != null) l.onError(e.getMessage() == null ? "Tor bind error" : e.getMessage());
            });
        }
    }

    public synchronized void stop() {
        listener = null;
        ready = false;
        httpPort = 0;
        socksPort = 0;
        status = TorService.STATUS_OFF;
        if (statusReceiver != null) {
            try {
                LocalBroadcastManager.getInstance(app).unregisterReceiver(statusReceiver);
            } catch (Exception ignored) {
            }
            try {
                app.unregisterReceiver(statusReceiver);
            } catch (Exception ignored) {
            }
            statusReceiver = null;
        }
        if (bound && connection != null) {
            try {
                app.unbindService(connection);
            } catch (Exception ignored) {
            }
        }
        // Ask TorService to shut down native tor. Unbind alone can leave libtor
        // mid-lifecycle so a later start() aborts in hs_circuitmap_init.
        try {
            app.stopService(new Intent(app, TorService.class));
        } catch (Exception ignored) {
        }
        bound = false;
        service = null;
        connection = null;
    }

    private void ensureReceiver() {
        if (statusReceiver != null) return;
        statusReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (intent == null) return;
                String st = intent.getStringExtra(TorService.EXTRA_STATUS);
                if (st == null) return;
                status = st;
                Listener l = listener;
                if (TorService.STATUS_ON.equals(st)) {
                    tryPublishPorts();
                } else if (TorService.STATUS_OFF.equals(st) || TorService.STATUS_STOPPING.equals(st)) {
                    markOff();
                } else if (l != null) {
                    main.post(() -> l.onBootstrap(st));
                }
            }
        };
        IntentFilter filter = new IntentFilter(TorService.ACTION_STATUS);
        LocalBroadcastManager.getInstance(app).registerReceiver(statusReceiver, filter);
        // Also listen for global broadcasts used by some tor-android builds.
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                app.registerReceiver(statusReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                app.registerReceiver(statusReceiver, filter);
            }
        } catch (Exception ignored) {
        }
    }

    private void tryPublishPorts() {
        main.post(() -> {
            TorService svc = service;
            if (svc == null) return;
            // Control connection / ports appear slightly after bind.
            ioPollPorts(0);
        });
    }

    private void ioPollPorts(int attempt) {
        new Thread(() -> {
            TorService svc = service;
            if (svc == null) return;
            int http = 0;
            int socks = 0;
            try {
                http = svc.getHttpTunnelPort();
                socks = svc.getSocksPort();
            } catch (Exception e) {
                dbgWarn("port read: " + e);
            }
            if (http <= 0 && socks <= 0) {
                if (attempt < 40) { // ~20s
                    try {
                        Thread.sleep(500);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                    ioPollPorts(attempt + 1);
                    return;
                }
                Listener l = listener;
                main.post(() -> {
                    if (l != null) l.onError("Tor started without proxy port");
                });
                return;
            }
            synchronized (EmbeddedTor.this) {
                httpPort = http > 0 ? http : 0;
                socksPort = socks > 0 ? socks : 0;
                // Prefer HTTP for OkHttp; if only SOCKS, still mark ready with socks mirrored.
                if (httpPort <= 0) httpPort = 0;
                ready = httpPort > 0 || socksPort > 0;
                status = TorService.STATUS_ON;
            }
            final int fHttp = httpPort;
            final int fSocks = socksPort;
            Listener l = listener;
            main.post(() -> {
                dbg("Tor ready http=" + fHttp + " socks=" + fSocks);
                if (l != null) l.onReady(fHttp, fSocks);
            });
        }, "sec-tor-ports").start();
    }

    private void markOff() {
        synchronized (this) {
            ready = false;
            httpPort = 0;
            socksPort = 0;
            status = TorService.STATUS_OFF;
        }
        Listener l = listener;
        main.post(() -> {
            if (l != null) l.onOff();
        });
    }
}
