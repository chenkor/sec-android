package com.sec.vault.net;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.Handler;
import android.os.Looper;

/**
 * Detects when Wi‑Fi and cellular radios are both unavailable (disabled / no network).
 */
public final class NetworkMonitor {
    public interface Listener {
        /** {@code true} when at least Wi‑Fi or cellular transport is usable. */
        void onRadioState(boolean wifiOrCellUp);
    }

    private final ConnectivityManager cm;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private ConnectivityManager.NetworkCallback callback;
    private boolean lastUp = true;
    private boolean hasEmitted = false;

    public NetworkMonitor(Context context, Listener listener) {
        this.cm = (ConnectivityManager) context.getApplicationContext()
                .getSystemService(Context.CONNECTIVITY_SERVICE);
        this.listener = listener;
    }

    public void start() {
        if (cm == null || callback != null) return;
        emit();
        callback = new ConnectivityManager.NetworkCallback() {
            @Override public void onAvailable(Network network) { emit(); }
            @Override public void onLost(Network network) { emit(); }
            @Override public void onCapabilitiesChanged(Network network, NetworkCapabilities caps) { emit(); }
        };
        NetworkRequest req = new NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build();
        try {
            cm.registerNetworkCallback(req, callback);
        } catch (Exception e) {
            try {
                cm.registerDefaultNetworkCallback(callback);
            } catch (Exception ignored) {
            }
        }
        // Also poll lightly — some OEMs lag on callbacks when toggles flip.
        main.postDelayed(poll, 2000);
    }

    public void stop() {
        main.removeCallbacks(poll);
        if (cm != null && callback != null) {
            try {
                cm.unregisterNetworkCallback(callback);
            } catch (Exception ignored) {
            }
            callback = null;
        }
    }

    public boolean isWifiOrCellUp() {
        return computeUp();
    }

    private final Runnable poll = new Runnable() {
        @Override
        public void run() {
            emit();
            if (callback != null) main.postDelayed(this, 4000);
        }
    };

    private void emit() {
        boolean up = computeUp();
        if (hasEmitted && up == lastUp) return;
        hasEmitted = true;
        lastUp = up;
        main.post(() -> listener.onRadioState(up));
    }

    private boolean computeUp() {
        if (cm == null) return false;
        Network[] nets = cm.getAllNetworks();
        if (nets == null) return false;
        for (Network n : nets) {
            NetworkCapabilities caps = cm.getNetworkCapabilities(n);
            if (caps == null) continue;
            boolean transport = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                    || caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR);
            if (!transport) continue;
            // Radio present and network has internet capability (even if not yet validated).
            if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
                return true;
            }
        }
        return false;
    }
}
