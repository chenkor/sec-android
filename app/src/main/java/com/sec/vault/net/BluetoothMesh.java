package com.sec.vault.net;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothServerSocket;
import android.bluetooth.BluetoothSocket;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import com.sec.vault.nostr.NostrEvent;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Classic Bluetooth RFCOMM mesh: every device is a server and a client.
 * Frames are newline-delimited JSON carrying signed Nostr events.
 */
public final class BluetoothMesh {
    public static final UUID SEC_UUID = UUID.fromString("5ec00001-7a7a-4c4c-8e8e-5ec5ec5ec5ec");
    private static final String SERVICE = "SEC-P2P";

    public interface Listener {
        void onPeerEvent(NostrEvent event);
        void onMeshStatus(int peers);
        void onMeshError(String message);
    }

    private final Context app;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newCachedThreadPool();
    private final Map<String, Peer> peers = new ConcurrentHashMap<>();
    private final Set<String> connecting = ConcurrentHashMap.newKeySet();
    private final AtomicBoolean running = new AtomicBoolean(false);

    private BluetoothServerSocket serverSocket;
    private Thread acceptThread;
    private BroadcastReceiver discoveryReceiver;

    public BluetoothMesh(Context context, Listener listener) {
        this.app = context.getApplicationContext();
        this.listener = listener;
    }

    public boolean isRunning() {
        return running.get();
    }

    public int peerCount() {
        return peers.size();
    }

    @SuppressLint("MissingPermission")
    public synchronized void start() {
        if (running.get()) return;
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        if (adapter == null) {
            listener.onMeshError("Bluetooth indisponible sur cet appareil");
            return;
        }
        if (!adapter.isEnabled()) {
            listener.onMeshError("Active le Bluetooth pour le mode P2P");
            return;
        }
        running.set(true);
        try {
            // Prefer a recognizable name for discovery (best-effort).
            String name = adapter.getName();
            if (name == null || !name.startsWith("SEC-")) {
                try {
                    adapter.setName("SEC-" + Integer.toHexString(android.os.Process.myPid() % 0xffff));
                } catch (Exception ignored) {
                }
            }
        } catch (Exception ignored) {
        }

        io.execute(this::acceptLoop);
        registerDiscovery();
        startDiscovery();
        // Also try already-bonded devices.
        tryBonded(adapter);
        emitStatus();
    }

    public synchronized void stop() {
        running.set(false);
        unregisterDiscovery();
        try {
            if (serverSocket != null) serverSocket.close();
        } catch (Exception ignored) {
        }
        serverSocket = null;
        for (Peer p : peers.values()) p.close();
        peers.clear();
        connecting.clear();
        emitStatus();
    }

    /** Drop bulky frames (voice wraps) — keep RFCOMM mesh for tiny control/text. */
    private static final int MAX_FRAME_CHARS = 12_000;

    public void broadcast(NostrEvent event) {
        if (!running.get() || event == null) return;
        if (event.content != null && event.content.length() > 3000) return;
        String frame;
        try {
            JSONObject o = new JSONObject();
            o.put("t", "EVENT");
            o.put("e", event.toJson());
            frame = o.toString();
        } catch (Exception e) {
            return;
        }
        if (frame.length() > MAX_FRAME_CHARS) return;
        for (Peer p : peers.values()) {
            p.send(frame);
        }
    }

    @SuppressLint("MissingPermission")
    private void acceptLoop() {
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        if (adapter == null) return;
        try {
            serverSocket = adapter.listenUsingInsecureRfcommWithServiceRecord(SERVICE, SEC_UUID);
        } catch (Exception e) {
            main.post(() -> listener.onMeshError("Serveur BT: " + e.getMessage()));
            return;
        }
        while (running.get()) {
            try {
                BluetoothSocket socket = serverSocket.accept();
                if (socket != null) attachPeer(socket, true);
            } catch (Exception e) {
                if (running.get()) {
                    main.post(() -> listener.onMeshError("Accept BT: " + e.getMessage()));
                }
                break;
            }
        }
    }

    @SuppressLint("MissingPermission")
    private void tryBonded(BluetoothAdapter adapter) {
        try {
            Set<BluetoothDevice> bonded = adapter.getBondedDevices();
            if (bonded == null) return;
            for (BluetoothDevice d : bonded) connectDevice(d);
        } catch (Exception ignored) {
        }
    }

    @SuppressLint("MissingPermission")
    private void connectDevice(BluetoothDevice device) {
        if (device == null || !running.get()) return;
        String addr = device.getAddress();
        if (addr == null || peers.containsKey(addr) || !connecting.add(addr)) return;
        io.execute(() -> {
            BluetoothSocket socket = null;
            try {
                socket = device.createInsecureRfcommSocketToServiceRecord(SEC_UUID);
                BluetoothAdapter.getDefaultAdapter().cancelDiscovery();
                socket.connect();
                attachPeer(socket, false);
            } catch (Exception e) {
                try {
                    if (socket != null) socket.close();
                } catch (Exception ignored) {
                }
            } finally {
                connecting.remove(addr);
            }
        });
    }

    private void attachPeer(BluetoothSocket socket, boolean inbound) {
        if (!running.get()) {
            try {
                socket.close();
            } catch (Exception ignored) {
            }
            return;
        }
        String addr;
        try {
            addr = socket.getRemoteDevice().getAddress();
        } catch (Exception e) {
            addr = "unknown-" + System.identityHashCode(socket);
        }
        Peer existing = peers.get(addr);
        if (existing != null) {
            try {
                socket.close();
            } catch (Exception ignored) {
            }
            return;
        }
        Peer peer = new Peer(addr, socket);
        peers.put(addr, peer);
        emitStatus();
        io.execute(peer::readLoop);
        // Announce ourselves
        try {
            JSONObject hello = new JSONObject();
            hello.put("t", "HELLO");
            hello.put("v", 1);
            peer.send(hello.toString());
        } catch (Exception ignored) {
        }
    }

    @SuppressLint("MissingPermission")
    private void startDiscovery() {
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        if (adapter == null || !running.get()) return;
        try {
            if (adapter.isDiscovering()) adapter.cancelDiscovery();
            adapter.startDiscovery();
        } catch (Exception e) {
            main.post(() -> listener.onMeshError("Scan BT: " + e.getMessage()));
        }
        // Refresh discovery every 25s while mesh is up.
        main.postDelayed(() -> {
            if (running.get()) startDiscovery();
        }, 25_000);
    }

    private void registerDiscovery() {
        if (discoveryReceiver != null) return;
        discoveryReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (!running.get()) return;
                String action = intent.getAction();
                if (BluetoothDevice.ACTION_FOUND.equals(action)) {
                    BluetoothDevice device = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
                    if (device == null) return;
                    String name = safeName(device);
                    // Only peers advertising the SEC- name prefix (set on mesh start).
                    if (name != null && name.startsWith("SEC-")) {
                        connectDevice(device);
                    }
                }
            }
        };
        IntentFilter filter = new IntentFilter(BluetoothDevice.ACTION_FOUND);
        if (Build.VERSION.SDK_INT >= 33) {
            app.registerReceiver(discoveryReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            app.registerReceiver(discoveryReceiver, filter);
        }
    }

    @SuppressLint("MissingPermission")
    private static String safeName(BluetoothDevice device) {
        try {
            return device.getName();
        } catch (Exception e) {
            return null;
        }
    }

    private void unregisterDiscovery() {
        if (discoveryReceiver == null) return;
        try {
            app.unregisterReceiver(discoveryReceiver);
        } catch (Exception ignored) {
        }
        discoveryReceiver = null;
        try {
            BluetoothAdapter a = BluetoothAdapter.getDefaultAdapter();
            if (a != null && a.isDiscovering()) a.cancelDiscovery();
        } catch (Exception ignored) {
        }
    }

    private void emitStatus() {
        int n = peers.size();
        main.post(() -> listener.onMeshStatus(n));
    }

    private final class Peer {
        final String addr;
        final BluetoothSocket socket;
        private BufferedWriter writer;
        private final Object writeLock = new Object();

        Peer(String addr, BluetoothSocket socket) {
            this.addr = addr;
            this.socket = socket;
            try {
                writer = new BufferedWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8));
            } catch (Exception ignored) {
            }
        }

        void send(String line) {
            synchronized (writeLock) {
                try {
                    if (writer == null) return;
                    writer.write(line);
                    writer.write('\n');
                    writer.flush();
                } catch (Exception e) {
                    close();
                }
            }
        }

        void readLoop() {
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while (running.get() && (line = reader.readLine()) != null) {
                    if (line.length() > 400_000) continue;
                    handleFrame(line, this);
                }
            } catch (Exception ignored) {
            } finally {
                close();
            }
        }

        void close() {
            peers.remove(addr, this);
            try {
                socket.close();
            } catch (Exception ignored) {
            }
            emitStatus();
        }
    }

    private void handleFrame(String line, Peer from) {
        try {
            JSONObject o = new JSONObject(line);
            String t = o.optString("t", "");
            if ("EVENT".equals(t)) {
                if (line.length() > MAX_FRAME_CHARS) return;
                NostrEvent event = NostrEvent.fromJson(o.getJSONObject("e"));
                if (!event.verify()) return;
                // Never flood mesh with voice-sized ciphertext (local ingest OK if somehow received).
                boolean bulky = event.content != null && event.content.length() > 3000;
                if (!bulky) {
                    main.post(() -> listener.onPeerEvent(event));
                    for (Peer p : peers.values()) {
                        if (p != from) p.send(line);
                    }
                }
            }
        } catch (Exception ignored) {
        }
    }
}
