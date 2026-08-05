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
import android.os.ParcelUuid;

import com.sec.vault.nostr.NostrEvent;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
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
    public static final UUID SEC_UUID = UUID.fromString("a7c3e901-4b2d-4f8a-9e1c-6d5b8a0f2e44");
    private static final String SERVICE = "DataLink";
    private static final int MAX_FRAME_CHARS = 12_000;
    private static final long BOND_RETRY_MS = 10_000L;
    private static final long DISCOVERY_EVERY_MS = 20_000L;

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
    private final Map<String, String> connecting = new ConcurrentHashMap<>();
    private final Set<String> uuidProbe = ConcurrentHashMap.newKeySet();
    private final Map<String, BtDebugLog.DeviceInfo> seen = BtDebugLog.newDeviceMap();
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final BtDebugLog dbg = BtDebugLog.get();

    private BluetoothServerSocket serverSocket;
    private BroadcastReceiver discoveryReceiver;
    private boolean advertising;
    private boolean discovering;
    private String phase = "idle";

    private final Runnable bondRetry = new Runnable() {
        @Override public void run() {
            if (!running.get()) return;
            BluetoothAdapter a = BluetoothAdapter.getDefaultAdapter();
            if (a != null) {
                dbg.push("discover", "bonded-retry", "retrying bonded devices", null);
                tryBonded(a);
            }
            publishDebugState();
            main.postDelayed(this, BOND_RETRY_MS);
        }
    };
    private final Runnable discoveryTick = new Runnable() {
        @Override public void run() {
            if (!running.get()) return;
            startDiscovery();
            main.postDelayed(this, DISCOVERY_EVERY_MS);
        }
    };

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
        if (running.get()) {
            dbg.push("info", "start", "already running", null);
            publishDebugState();
            return;
        }
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        if (adapter == null) {
            listener.onMeshError("Bluetooth unavailable on this device");
            dbg.push("error", "start", "Bluetooth unavailable", null);
            return;
        }
        if (!adapter.isEnabled()) {
            listener.onMeshError("Turn on Bluetooth for P2P mode");
            dbg.push("error", "start", "Bluetooth adapter off", null);
            return;
        }
        running.set(true);
        phase = "starting";
        dbg.push("info", "start", "mesh starting. UUID " + SEC_UUID, null);
        publishDebugState();

        io.execute(this::acceptLoop);
        registerReceiver();
        tryBonded(adapter);
        startDiscovery();
        main.postDelayed(bondRetry, BOND_RETRY_MS);
        main.postDelayed(discoveryTick, DISCOVERY_EVERY_MS);
        emitStatus();
        publishDebugState();
    }

    public synchronized void stop() {
        running.set(false);
        main.removeCallbacks(bondRetry);
        main.removeCallbacks(discoveryTick);
        unregisterReceiver();
        try {
            if (serverSocket != null) serverSocket.close();
        } catch (Exception ignored) {
        }
        serverSocket = null;
        for (Peer p : peers.values()) p.closeQuiet();
        peers.clear();
        connecting.clear();
        uuidProbe.clear();
        advertising = false;
        discovering = false;
        phase = "idle";
        dbg.push("info", "stop", "mesh stopped", null);
        emitStatus();
        publishDebugState();
    }

    public void broadcast(NostrEvent event) {
        if (!running.get() || event == null) {
            dbg.push("send", "drop", "broadcast skipped. Mesh not running", null);
            return;
        }
        if (event.content != null && event.content.length() > 3000) {
            dbg.push("send", "drop", "EVENT too large for BT", null);
            return;
        }
        String frame;
        try {
            JSONObject o = new JSONObject();
            o.put("t", "EVENT");
            o.put("e", event.toJson());
            frame = o.toString();
        } catch (Exception e) {
            return;
        }
        if (frame.length() > MAX_FRAME_CHARS) {
            dbg.push("send", "drop", "frame too large", null);
            return;
        }
        if (peers.isEmpty()) {
            dbg.push("send", "queued-no-peer", "no peers. Drop EVENT (" + frame.length() + " B)", null);
            return;
        }
        for (Peer p : peers.values()) {
            p.send(frame);
            dbg.push("send", "event", "EVENT → " + p.label + " (" + frame.length() + " B)", p.addr);
        }
    }

    @SuppressLint("MissingPermission")
    private void acceptLoop() {
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        if (adapter == null) return;
        try {
            // Insecure listener is required for the pairing-free mesh: a secure
            // RFCOMM server only accepts bonded peers. Inbound frames are
            // authenticated at the application layer instead (see onLine).
            dbg.push("advertise", "listen", "listenUsingInsecureRfcomm DataLink", null);
            serverSocket = adapter.listenUsingInsecureRfcommWithServiceRecord(SERVICE, SEC_UUID);
            advertising = true;
            phase = peers.isEmpty() ? "listening" : "linked";
            dbg.push("advertise", "ok", "SDP advertising DataLink / " + SEC_UUID, null);
            publishDebugState();
        } catch (Exception e) {
            advertising = false;
            phase = "advertise-fail";
            dbg.push("error", "advertise", "BT server: " + e.getMessage(), null);
            main.post(() -> listener.onMeshError("BT server: " + e.getMessage()));
            publishDebugState();
            return;
        }
        while (running.get()) {
            try {
                BluetoothSocket socket = serverSocket.accept();
                if (socket != null) {
                    dbg.push("peer", "inbound", "incoming RFCOMM connection", null);
                    attachPeer(socket, true);
                }
            } catch (Exception e) {
                if (running.get()) {
                    dbg.push("error", "accept", String.valueOf(e.getMessage()), null);
                    main.post(() -> listener.onMeshError("Accept BT: " + e.getMessage()));
                }
                break;
            }
        }
        advertising = false;
        publishDebugState();
    }

    @SuppressLint("MissingPermission")
    private void tryBonded(BluetoothAdapter adapter) {
        try {
            Set<BluetoothDevice> bonded = adapter.getBondedDevices();
            if (bonded == null) {
                dbg.push("discover", "paired", "bonded list null", null);
                return;
            }
            dbg.push("discover", "paired", "system-paired devices: " + bonded.size(), null);
            for (BluetoothDevice d : bonded) {
                remember(d, false, true);
                connectDevice(d, true, "paired");
            }
            publishDebugState();
        } catch (Exception e) {
            dbg.push("error", "paired", String.valueOf(e.getMessage()), null);
        }
    }

    @SuppressLint("MissingPermission")
    private static boolean hasSecUuid(BluetoothDevice device) {
        try {
            ParcelUuid[] uuids = device.getUuids();
            if (uuids == null) return false;
            for (ParcelUuid u : uuids) {
                if (u != null && SEC_UUID.equals(u.getUuid())) return true;
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    @SuppressLint("MissingPermission")
    private void remember(BluetoothDevice device, boolean hasService, boolean paired) {
        if (device == null) return;
        String addr = device.getAddress();
        if (addr == null) return;
        String name = "";
        try { name = device.getName(); } catch (Exception ignored) { }
        boolean svc = hasService || hasSecUuid(device);
        boolean bond = paired;
        try { bond = bond || device.getBondState() == BluetoothDevice.BOND_BONDED; } catch (Exception ignored) { }
        seen.put(addr, new BtDebugLog.DeviceInfo(addr, name == null ? "" : name, svc, bond, System.currentTimeMillis()));
    }

    @SuppressLint("MissingPermission")
    private void connectDevice(BluetoothDevice device, boolean bondedOrKnownService, String via) {
        if (device == null || !running.get()) return;
        String addr = device.getAddress();
        if (addr == null || peers.containsKey(addr)) return;
        String name = "";
        try { name = device.getName(); } catch (Exception ignored) { }
        if (name == null || name.isEmpty()) name = addr;
        if (connecting.putIfAbsent(addr, name) != null) return;

        if (!bondedOrKnownService && !hasSecUuid(device)) {
            connecting.remove(addr);
            remember(device, false, false);
            probeUuids(device);
            publishDebugState();
            return;
        }

        remember(device, hasSecUuid(device), bondedOrKnownService);
        final String label = name;
        dbg.push("connect", "try", "connecting via " + via + " → " + label, addr);
        publishDebugState();

        io.execute(() -> {
            BluetoothSocket socket = null;
            boolean bonded = false;
            try {
                bonded = device.getBondState() == BluetoothDevice.BOND_BONDED;
            } catch (Exception ignored) {
            }
            try {
                // Prefer authenticated + encrypted RFCOMM whenever the peer is
                // already bonded; only unbonded peers fall back to the insecure
                // socket, which the pairing-free mesh depends on. Everything on
                // the wire is signed and gift wraps are NIP-44 encrypted, so the
                // insecure link costs metadata exposure, not message secrecy.
                if (bonded) {
                    dbg.push("probe", "sdp", "createRfcommSocketToServiceRecord (bonded)", addr);
                    socket = device.createRfcommSocketToServiceRecord(SEC_UUID);
                } else {
                    dbg.push("probe", "sdp", "createInsecureRfcommSocketToServiceRecord", addr);
                    socket = device.createInsecureRfcommSocketToServiceRecord(SEC_UUID);
                }
                BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
                if (adapter != null && adapter.isDiscovering()) {
                    adapter.cancelDiscovery();
                    discovering = false;
                }
                socket.connect();
                attachPeer(socket, false);
            } catch (Exception e) {
                dbg.push("connect", "fail", label + ": " + e.getMessage(), addr);
                try {
                    if (socket != null) socket.close();
                } catch (Exception ignored) {
                }
            } finally {
                connecting.remove(addr);
                publishDebugState();
            }
        });
    }

    @SuppressLint("MissingPermission")
    private void probeUuids(BluetoothDevice device) {
        if (device == null) return;
        String addr = device.getAddress();
        if (addr == null || !uuidProbe.add(addr)) return;
        dbg.push("probe", "fetch", "fetchUuidsWithSdp", addr);
        try {
            device.fetchUuidsWithSdp();
        } catch (Exception e) {
            uuidProbe.remove(addr);
            dbg.push("probe", "fail", String.valueOf(e.getMessage()), addr);
        }
        main.postDelayed(() -> uuidProbe.remove(addr), 30_000);
    }

    @SuppressLint("MissingPermission")
    private synchronized void attachPeer(BluetoothSocket socket, boolean inbound) {
        if (!running.get()) {
            try { socket.close(); } catch (Exception ignored) { }
            return;
        }
        String addr;
        String label;
        try {
            BluetoothDevice remote = socket.getRemoteDevice();
            addr = remote.getAddress();
            label = remote.getName();
            if (label == null || label.isEmpty()) label = addr;
            remember(remote, true, remote.getBondState() == BluetoothDevice.BOND_BONDED);
        } catch (Exception e) {
            addr = "unknown-" + System.identityHashCode(socket);
            label = addr;
        }
        Peer existing = peers.get(addr);
        if (existing != null) {
            dbg.push("peer", "dup", "already linked to " + label, addr);
            try { socket.close(); } catch (Exception ignored) { }
            return;
        }
        Peer peer = new Peer(addr, label, socket);
        peers.put(addr, peer);
        phase = "linked";
        dbg.push("peer", "up", (inbound ? "IN. " : "OUT ") + label + " linked", addr);
        emitStatus();
        publishDebugState();
        io.execute(peer::readLoop);
        try {
            JSONObject hello = new JSONObject();
            hello.put("t", "HELLO");
            hello.put("v", 1);
            peer.send(hello.toString());
            dbg.push("send", "hello", "HELLO → " + label, addr);
        } catch (Exception ignored) {
        }
    }

    @SuppressLint("MissingPermission")
    private void startDiscovery() {
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        if (adapter == null || !running.get()) return;
        if (!peers.isEmpty()) {
            dbg.push("discover", "skip", "already have peers. Skip inquiry", null);
            return;
        }
        try {
            if (adapter.isDiscovering()) adapter.cancelDiscovery();
            boolean ok = adapter.startDiscovery();
            discovering = ok;
            phase = peers.isEmpty() ? "scanning" : "linked";
            dbg.push("discover", ok ? "start" : "fail",
                    ok ? "classic inquiry started" : "startDiscovery returned false", null);
            publishDebugState();
        } catch (Exception e) {
            discovering = false;
            dbg.push("error", "scan", String.valueOf(e.getMessage()), null);
            main.post(() -> listener.onMeshError("Scan BT: " + e.getMessage()));
            publishDebugState();
        }
    }

    private void registerReceiver() {
        if (discoveryReceiver != null) return;
        discoveryReceiver = new BroadcastReceiver() {
            @Override
            @SuppressLint("MissingPermission")
            public void onReceive(Context context, Intent intent) {
                if (!running.get()) return;
                String action = intent.getAction();
                if (BluetoothDevice.ACTION_FOUND.equals(action)) {
                    BluetoothDevice device = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
                    if (device == null) return;
                    boolean bonded = false;
                    try {
                        bonded = device.getBondState() == BluetoothDevice.BOND_BONDED;
                    } catch (Exception ignored) {
                    }
                    remember(device, hasSecUuid(device), bonded);
                    String name = "";
                    try { name = device.getName(); } catch (Exception ignored) { }
                    dbg.push("discover", "found",
                            (name == null || name.isEmpty() ? device.getAddress() : name)
                                    + (bonded ? " (paired)" : ""),
                            device.getAddress());
                    connectDevice(device, bonded || hasSecUuid(device), bonded ? "found-paired" : "found");
                    publishDebugState();
                } else if (BluetoothDevice.ACTION_UUID.equals(action)) {
                    BluetoothDevice device = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
                    if (device == null) return;
                    boolean hit = hasSecUuid(device);
                    remember(device, hit, false);
                    dbg.push("probe", hit ? "hit" : "miss",
                            hit ? "DataLink UUID present" : "no DataLink UUID",
                            device.getAddress());
                    if (hit) connectDevice(device, true, "uuid");
                    publishDebugState();
                } else if (BluetoothDevice.ACTION_BOND_STATE_CHANGED.equals(action)) {
                    BluetoothDevice device = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
                    int state = intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.BOND_NONE);
                    if (device != null && state == BluetoothDevice.BOND_BONDED) {
                        dbg.push("discover", "bond", "device bonded. Connecting", device.getAddress());
                        remember(device, hasSecUuid(device), true);
                        connectDevice(device, true, "bond");
                        publishDebugState();
                    }
                } else if (BluetoothAdapter.ACTION_DISCOVERY_FINISHED.equals(action)) {
                    discovering = false;
                    dbg.push("discover", "done", "inquiry finished", null);
                    publishDebugState();
                }
            }
        };
        IntentFilter filter = new IntentFilter();
        filter.addAction(BluetoothDevice.ACTION_FOUND);
        filter.addAction(BluetoothDevice.ACTION_UUID);
        filter.addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED);
        filter.addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED);
        if (Build.VERSION.SDK_INT >= 33) {
            app.registerReceiver(discoveryReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            app.registerReceiver(discoveryReceiver, filter);
        }
    }

    private void unregisterReceiver() {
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
        discovering = false;
    }

    private void emitStatus() {
        int n = peers.size();
        main.post(() -> listener.onMeshStatus(n));
    }

    private void publishDebugState() {
        List<BtDebugLog.PeerInfo> peerInfos = new ArrayList<>();
        for (Peer p : peers.values()) {
            peerInfos.add(new BtDebugLog.PeerInfo(p.addr, p.label, p.since));
        }
        List<BtDebugLog.DeviceInfo> connectingInfos = new ArrayList<>();
        for (Map.Entry<String, String> e : connecting.entrySet()) {
            connectingInfos.add(new BtDebugLog.DeviceInfo(e.getKey(), e.getValue(), false, false,
                    System.currentTimeMillis()));
        }
        String p = phase;
        if (running.get() && !peers.isEmpty()) p = "linked";
        dbg.setState(new BtDebugLog.State(
                running.get(),
                advertising,
                discovering,
                p,
                peerInfos,
                connectingInfos,
                BtDebugLog.devicesFromMap(seen),
                false
        ));
    }

    private final class Peer {
        final String addr;
        final String label;
        final long since;
        final BluetoothSocket socket;
        private BufferedWriter writer;
        private final Object writeLock = new Object();

        Peer(String addr, String label, BluetoothSocket socket) {
            this.addr = addr;
            this.label = label;
            this.since = System.currentTimeMillis();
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
                while (running.get() && (line = readBoundedLine(reader)) != null) {
                    handleFrame(line, this);
                }
            } catch (Exception e) {
                dbg.push("peer", "closed", label + ": " + e.getMessage(), addr);
            } finally {
                close();
            }
        }

        /**
         * BufferedReader.readLine() grows without limit, so an unbonded peer in RF
         * range could exhaust memory just by never sending a newline. Frames are
         * capped at 12 kB on send, so anything past MAX_FRAME_CHARS is hostile.
         */
        private String readBoundedLine(BufferedReader reader) throws java.io.IOException {
            StringBuilder sb = new StringBuilder(256);
            int c;
            while ((c = reader.read()) >= 0) {
                if (c == '\n') return sb.toString();
                if (c == '\r') continue;
                if (sb.length() >= MAX_FRAME_CHARS) throw new java.io.IOException("frame too large");
                sb.append((char) c);
            }
            return sb.length() > 0 ? sb.toString() : null;
        }

        void closeQuiet() {
            peers.remove(addr, this);
            try { socket.close(); } catch (Exception ignored) { }
        }

        void close() {
            boolean removed = peers.remove(addr, this);
            try { socket.close(); } catch (Exception ignored) { }
            if (removed) {
                dbg.push("peer", "down", label + " disconnected", addr);
                phase = peers.isEmpty() ? (advertising ? "listening" : "scanning") : "linked";
                emitStatus();
                publishDebugState();
            }
        }
    }

    private void handleFrame(String line, Peer from) {
        try {
            JSONObject o = new JSONObject(line);
            String t = o.optString("t", "");
            if ("EVENT".equals(t)) {
                if (line.length() > MAX_FRAME_CHARS) {
                    dbg.push("recv", "drop", "EVENT too large from " + from.label, from.addr);
                    return;
                }
                NostrEvent event = NostrEvent.fromJson(o.getJSONObject("e"));
                if (!event.verify()) {
                    dbg.push("recv", "bad", "EVENT verify failed from " + from.label, from.addr);
                    return;
                }
                boolean bulky = event.content != null && event.content.length() > 3000;
                String id = event.id == null ? "" : event.id;
                dbg.push("recv", bulky ? "drop-bulky" : "event",
                        "EVENT from " + from.label
                                + (id.isEmpty() ? "" : " id=" + id.substring(0, Math.min(12, id.length())))
                                + " (" + line.length() + " B)",
                        from.addr);
                if (!bulky) {
                    main.post(() -> listener.onPeerEvent(event));
                    for (Peer p : peers.values()) {
                        if (p != from) {
                            p.send(line);
                            dbg.push("send", "flood", "EVENT → " + p.label, p.addr);
                        }
                    }
                }
            } else if ("HELLO".equals(t)) {
                dbg.push("recv", "hello", "HELLO from " + from.label, from.addr);
            } else if ("IDENTITY".equals(t)) {
                dbg.push("recv", "identity", "IDENTITY from " + from.label, from.addr);
            } else {
                dbg.push("recv", "other", "frame t=" + t + " from " + from.label, from.addr);
            }
        } catch (Exception e) {
            dbg.push("recv", "bad", "bad frame from " + from.label, from.addr);
        }
    }
}
