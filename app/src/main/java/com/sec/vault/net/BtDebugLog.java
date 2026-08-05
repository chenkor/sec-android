package com.sec.vault.net;

import android.os.Handler;
import android.os.Looper;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Live Bluetooth debug ring-buffer shared by {@link BluetoothMesh} and the Debug tab.
 */
public final class BtDebugLog {
    public static final int MAX = 400;

    public interface Listener {
        void onDebug(Entry entry);
        void onState(State state);
    }

    public static final class Entry {
        public final long ts;
        public final String kind;
        public final String phase;
        public final String msg;
        public final String device;

        public Entry(long ts, String kind, String phase, String msg, String device) {
            this.ts = ts;
            this.kind = kind == null ? "info" : kind;
            this.phase = phase == null ? "" : phase;
            this.msg = msg == null ? "" : msg;
            this.device = device == null ? "" : device;
        }
    }

    public static final class DeviceInfo {
        public final String id;
        public final String name;
        public final boolean hasService;
        public final boolean paired;
        public final long lastSeen;

        public DeviceInfo(String id, String name, boolean hasService, boolean paired, long lastSeen) {
            this.id = id == null ? "" : id;
            this.name = name == null ? "" : name;
            this.hasService = hasService;
            this.paired = paired;
            this.lastSeen = lastSeen;
        }
    }

    public static final class PeerInfo {
        public final String id;
        public final String name;
        public final long since;

        public PeerInfo(String id, String name, long since) {
            this.id = id == null ? "" : id;
            this.name = name == null ? "" : name;
            this.since = since;
        }
    }

    public static final class State {
        public final boolean running;
        public final boolean advertising;
        public final boolean discovering;
        public final String phase;
        public final List<PeerInfo> peers;
        public final List<DeviceInfo> connecting;
        public final List<DeviceInfo> servers;
        public final boolean identity;

        public State(boolean running, boolean advertising, boolean discovering, String phase,
                     List<PeerInfo> peers, List<DeviceInfo> connecting, List<DeviceInfo> servers,
                     boolean identity) {
            this.running = running;
            this.advertising = advertising;
            this.discovering = discovering;
            this.phase = phase == null ? "idle" : phase;
            this.peers = peers == null ? Collections.emptyList() : peers;
            this.connecting = connecting == null ? Collections.emptyList() : connecting;
            this.servers = servers == null ? Collections.emptyList() : servers;
            this.identity = identity;
        }
    }

    private static final BtDebugLog INSTANCE = new BtDebugLog();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<Entry> log = new ArrayList<>();
    private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();
    private volatile State state = new State(false, false, false, "idle",
            Collections.emptyList(), Collections.emptyList(), Collections.emptyList(), false);

    public static BtDebugLog get() {
        return INSTANCE;
    }

    private BtDebugLog() {}

    public synchronized List<Entry> snapshotLog() {
        return new ArrayList<>(log);
    }

    public State snapshotState() {
        return state;
    }

    public void addListener(Listener l) {
        if (l != null) listeners.addIfAbsent(l);
    }

    public void removeListener(Listener l) {
        listeners.remove(l);
    }

    public void clear() {
        synchronized (this) {
            log.clear();
        }
        push("info", "clear", "debug log cleared", null);
    }

    public void push(String kind, String phase, String msg, String device) {
        Entry e = new Entry(System.currentTimeMillis(), kind, phase, msg, device);
        synchronized (this) {
            log.add(e);
            while (log.size() > MAX) log.remove(0);
        }
        main.post(() -> {
            for (Listener l : listeners) l.onDebug(e);
        });
    }

    public void setState(State s) {
        if (s == null) return;
        state = s;
        main.post(() -> {
            for (Listener l : listeners) l.onState(s);
        });
    }

    /** Merge helper used by the mesh to publish seen-device maps. */
    public static List<DeviceInfo> devicesFromMap(Map<String, DeviceInfo> map) {
        if (map == null || map.isEmpty()) return Collections.emptyList();
        List<DeviceInfo> out = new ArrayList<>(map.values());
        out.sort((a, b) -> {
            if (a.hasService != b.hasService) return a.hasService ? -1 : 1;
            if (a.paired != b.paired) return a.paired ? -1 : 1;
            return Long.compare(b.lastSeen, a.lastSeen);
        });
        return out;
    }

    public static Map<String, DeviceInfo> newDeviceMap() {
        return Collections.synchronizedMap(new LinkedHashMap<>());
    }
}
