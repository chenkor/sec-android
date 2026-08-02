package com.sec.vault.net;

import android.Manifest;
import android.app.Activity;
import android.bluetooth.BluetoothAdapter;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;

import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import java.util.ArrayList;
import java.util.List;

public final class BtPermissions {
    public static final int REQ_BT = 7101;
    public static final int REQ_DISCOVERABLE = 7102;

    private BtPermissions() {}

    public static String[] required() {
        if (Build.VERSION.SDK_INT >= 31) {
            return new String[]{
                    Manifest.permission.BLUETOOTH_CONNECT,
                    Manifest.permission.BLUETOOTH_SCAN,
                    Manifest.permission.BLUETOOTH_ADVERTISE
            };
        }
        return new String[]{
                Manifest.permission.BLUETOOTH,
                Manifest.permission.BLUETOOTH_ADMIN,
                Manifest.permission.ACCESS_FINE_LOCATION
        };
    }

    public static boolean hasAll(Activity activity) {
        for (String p : required()) {
            if (ContextCompat.checkSelfPermission(activity, p) != PackageManager.PERMISSION_GRANTED) {
                return false;
            }
        }
        return true;
    }

    public static void request(Activity activity) {
        List<String> need = new ArrayList<>();
        for (String p : required()) {
            if (ContextCompat.checkSelfPermission(activity, p) != PackageManager.PERMISSION_GRANTED) {
                need.add(p);
            }
        }
        if (!need.isEmpty()) {
            ActivityCompat.requestPermissions(activity, need.toArray(new String[0]), REQ_BT);
        }
    }

    /** Ask OS to make device discoverable so peers can find the SEC server. */
    public static void requestDiscoverable(Activity activity, int seconds) {
        Intent i = new Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE);
        i.putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, seconds);
        try {
            activity.startActivityForResult(i, REQ_DISCOVERABLE);
        } catch (Exception ignored) {
        }
    }

    public static void ensureAdapterOn(Activity activity) {
        BluetoothAdapter a = BluetoothAdapter.getDefaultAdapter();
        if (a != null && !a.isEnabled()) {
            try {
                activity.startActivity(new Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE));
            } catch (Exception ignored) {
            }
        }
    }
}
