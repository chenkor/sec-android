package com.sec.vault.nostr;

import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.InetSocketAddress;
import java.net.Proxy;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;

public final class RelayPool {
    public interface Listener {
        void onEvent(NostrEvent event, String fromUrl);
        void onStatus(int open, int total, boolean connecting);
    }

    public static class RelayState {
        public final String url;
        public final String state; // on / wait / off

        public RelayState(String url, String state) {
            this.url = url;
            this.state = state;
        }
    }

    private OkHttpClient client;
    private Proxy proxy;
    private boolean proxyLive;
    private String proxyLabel = "";
    private RelayPinner pinner;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Map<String, WebSocket> sockets = new ConcurrentHashMap<>();
    private final Map<String, String> states = new ConcurrentHashMap<>();
    private final Map<String, JSONArray> subs = new ConcurrentHashMap<>();
    private final Queue<String> pendingPublish = new ArrayDeque<>();
    private final List<String> urls = new ArrayList<>();
    private Listener listener;
    private boolean running;
    private int generation;
    private boolean torOnly;
    private boolean torEnabled;
    private boolean torBootstrapping;

    public RelayPool() {
        this.client = buildClient(null);
    }

    public void setListener(Listener listener) {
        this.listener = listener;
    }

    public void setPinner(RelayPinner pinner) {
        this.pinner = pinner;
        rebuildClient();
    }

    public synchronized void setTorOnly(boolean torOnly) {
        this.torOnly = torOnly;
    }

    public boolean isTorOnly() {
        return torOnly;
    }

    public synchronized void setTorEnabled(boolean enabled) {
        this.torEnabled = enabled;
        if (!enabled) {
            torBootstrapping = false;
            clearProxyLocked();
            rebuildClient();
        }
    }

    public synchronized void setTorBootstrapping(boolean bootstrapping) {
        this.torBootstrapping = bootstrapping;
        if (bootstrapping) proxyLive = false;
    }

    public boolean isTorBootstrapping() {
        return torBootstrapping;
    }

    /**
     * Point traffic at the in-app Tor HTTP CONNECT tunnel (preferred) or SOCKS.
     */
    public synchronized void setEmbeddedProxy(int httpPort, int socksPort) {
        torBootstrapping = false;
        if (httpPort > 0) {
            proxy = new Proxy(Proxy.Type.HTTP, new InetSocketAddress("127.0.0.1", httpPort));
            proxyLive = true;
            proxyLabel = "Tor:" + httpPort;
        } else if (socksPort > 0) {
            proxy = new Proxy(Proxy.Type.SOCKS, new InetSocketAddress("127.0.0.1", socksPort));
            proxyLive = true;
            proxyLabel = "SOCKS :" + socksPort;
        } else {
            clearProxyLocked();
        }
        rebuildClient();
    }

    public synchronized void clearProxy() {
        clearProxyLocked();
        rebuildClient();
    }

    private void clearProxyLocked() {
        proxy = null;
        proxyLive = false;
        proxyLabel = "";
    }

    public boolean hasProxy() {
        return proxy != null;
    }

    public boolean isProxyLive() {
        return proxyLive;
    }

    public String proxyLabel() {
        return proxyLabel == null ? "" : proxyLabel;
    }

    /** Short-timeout client for image/link embeds. Fails closed when Tor-only and proxy down. */
    public synchronized OkHttpClient mediaClient() {
        if (torEnabled && !proxyLive) {
            throw new IllegalStateException("media blocked until Tor is ready");
        }
        int ping = 15 + new java.security.SecureRandom().nextInt(20);
        OkHttpClient.Builder b = new OkHttpClient.Builder()
               .retryOnConnectionFailure(true)
               .followRedirects(true)
               .followSslRedirects(true)
               .connectTimeout(20, TimeUnit.SECONDS)
               .readTimeout(30, TimeUnit.SECONDS)
               .writeTimeout(20, TimeUnit.SECONDS)
               .callTimeout(45, TimeUnit.SECONDS)
               .pingInterval(ping, TimeUnit.SECONDS)
               .addInterceptor(chain -> chain.proceed(
                        chain.request().newBuilder().header("User-Agent", "").build()));
        if (proxy != null) b.proxy(proxy);
        return b.build();
    }

    private void rebuildClient() {
        this.client = buildClient(this.proxy);
    }

    private OkHttpClient buildClient(Proxy proxy) {
        int ping = 15 + new java.security.SecureRandom().nextInt(20);
        OkHttpClient.Builder b = new OkHttpClient.Builder()
               .pingInterval(ping, TimeUnit.SECONDS)
               .retryOnConnectionFailure(true)
               .connectTimeout(40, TimeUnit.SECONDS)
               .readTimeout(0, TimeUnit.MILLISECONDS)
               .writeTimeout(40, TimeUnit.SECONDS)
               .addInterceptor(chain -> chain.proceed(
                        chain.request().newBuilder().header("User-Agent", "").build()));
        if (proxy != null) b.proxy(proxy);
        if (pinner != null) pinner.apply(b);
        return b.build();
    }

    public synchronized void connect(List<String> relayUrls) {
        if (torEnabled && torOnly && !proxyLive) {
            disconnectSockets(false);
            running = true;
            urls.clear();
            urls.addAll(new LinkedHashSet<>(relayUrls));
            for (String url : urls) states.put(url, "off");
            emitStatus();
            return;
        }
        disconnectSockets(false);
        running = true;
        final int gen = generation;
        urls.clear();
        urls.addAll(new LinkedHashSet<>(relayUrls));
        for (String url : urls) {
            states.put(url, "wait");
            open(url, gen);
        }
        emitStatus();
    }

    private void open(String url, int gen) {
        if (!running || gen != generation || !urls.contains(url)) return;
        if (torEnabled && torOnly && !proxyLive) return;
        states.put(url, "wait");
        Request req = new Request.Builder().url(url).build();
        client.newWebSocket(req, new WebSocketListener() {
            @Override
            public void onOpen(WebSocket webSocket, Response response) {
                if (!running || gen != generation || !urls.contains(url)) {
                    webSocket.close(1000, "stale");
                    return;
                }
                sockets.put(url, webSocket);
                states.put(url, "on");
                for (JSONArray sub : subs.values()) {
                    webSocket.send(sub.toString());
                }
                flushPending(webSocket);
                emitStatus();
            }

            @Override
            public void onMessage(WebSocket webSocket, String text) {
                if (gen != generation) return;
                handleMessage(url, text);
            }

            @Override
            public void onClosing(WebSocket webSocket, int code, String reason) {
                webSocket.close(1000, null);
            }

            @Override
            public void onClosed(WebSocket webSocket, int code, String reason) {
                if (sockets.get(url) == webSocket) sockets.remove(url);
                if (running && gen == generation && urls.contains(url)) states.put(url, "off");
                emitStatus();
                scheduleReconnect(url, gen, 2500);
            }

            @Override
            public void onFailure(WebSocket webSocket, Throwable t, Response response) {
                if (sockets.get(url) == webSocket) sockets.remove(url);
                if (running && gen == generation && urls.contains(url)) states.put(url, "off");
                emitStatus();
                scheduleReconnect(url, gen, 3500);
            }
        });
    }

    private void scheduleReconnect(String url, int gen, long delayMs) {
        main.postDelayed(() -> {
            if (running && gen == generation && urls.contains(url) && !sockets.containsKey(url)) {
                if (torEnabled && torOnly && !proxyLive) {
                    emitStatus();
                    return;
                }
                open(url, gen);
                emitStatus();
            }
        }, delayMs);
    }

    private void handleMessage(String url, String text) {
        // Relays may batch frames with newlines.
        String[] parts = text.split("\n");
        for (String part : parts) {
            String line = part.trim();
            if (!line.isEmpty()) handleMessageOne(url, line);
        }
    }

    private void handleMessageOne(String url, String text) {
        try {
            JSONArray msg = new JSONArray(text);
            if (msg.length() < 2) return;
            String type = msg.getString(0);
            if ("EVENT".equals(type)) {
                if (msg.length() < 3) return;
                NostrEvent event = NostrEvent.fromJson(msg.getJSONObject(2));
                // Kind 1059: NIP-44 authenticates; skip brittle verify before unwrap.
                if (event.kind != GiftWrap.KIND_WRAP && !event.verify()) return;
                Listener l = listener;
                if (l != null) main.post(() -> l.onEvent(event, url));
            } else if ("OK".equals(type) && msg.length() >= 3) {
                boolean ok = msg.getBoolean(2);
                if (!ok) {
                    String reason = msg.length() > 3 ? msg.optString(3, "") : "";
                    // Relay URLs are linkable metadata. Keep them out of logcat on release.
                    if (com.sec.vault.BuildConfig.DEBUG) {
                        android.util.Log.w("relay", "OK false from " + url + ": " + reason);
                    }
                }
            }
        } catch (Exception ignored) {
        }
    }

    public synchronized void publish(NostrEvent event) {
        try {
            JSONArray msg = new JSONArray();
            msg.put("EVENT");
            msg.put(event.toJson());
            String payload = msg.toString();
            if (sockets.isEmpty()) {
                pendingPublish.offer(payload);
                while (pendingPublish.size() > 200) pendingPublish.poll();
                return;
            }
            for (WebSocket ws : sockets.values()) ws.send(payload);
        } catch (Exception ignored) {
        }
    }

    /** Publish only to listed relays (connected sockets or ephemeral). */
    public void publishOnlyTo(NostrEvent event, List<String> onlyUrls) {
        if (event == null || onlyUrls == null || onlyUrls.isEmpty()) return;
        if (torEnabled && torOnly && !proxyLive) return;
        try {
            JSONArray msg = new JSONArray();
            msg.put("EVENT");
            msg.put(event.toJson());
            String payload = msg.toString();
            boolean sent = false;
            for (String url : onlyUrls) {
                if (url == null || url.trim().isEmpty()) continue;
                String u = url.trim();
                WebSocket existing = sockets.get(u);
                if (existing != null) {
                    existing.send(payload);
                    sent = true;
                    continue;
                }
                Request req = new Request.Builder().url(u).build();
                client.newWebSocket(req, new WebSocketListener() {
                    @Override
                    public void onOpen(WebSocket webSocket, Response response) {
                        try {
                            webSocket.send(payload);
                        } finally {
                            webSocket.close(1000, "ephemeral");
                        }
                    }
                });
                sent = true;
            }
            if (!sent) {
                pendingPublish.offer(payload);
                while (pendingPublish.size() > 200) pendingPublish.poll();
            }
        } catch (Exception ignored) {
        }
    }

    public void publishAlsoTo(NostrEvent event, List<String> extraUrls) {
        publish(event);
        if (extraUrls == null || extraUrls.isEmpty()) return;
        publishOnlyTo(event, extraUrls);
    }

    private synchronized void flushPending(WebSocket ws) {
        if (pendingPublish.isEmpty()) return;
        List<String> copy = new ArrayList<>(pendingPublish);
        pendingPublish.clear();
        for (String payload : copy) {
            try {
                ws.send(payload);
            } catch (Exception ignored) {
            }
        }
        for (WebSocket other : sockets.values()) {
            if (other == ws) continue;
            for (String payload : copy) {
                try {
                    other.send(payload);
                } catch (Exception ignored) {
                }
            }
        }
    }

    public synchronized void flushAll(List<NostrEvent> extras) {
        if (extras != null) {
            for (NostrEvent e : extras) {
                if (e != null && (e.kind == GiftWrap.KIND_WRAP || e.kind == 0)) {
                    publish(e);
                }
            }
        }
        if (sockets.isEmpty()) return;
        List<String> copy = new ArrayList<>(pendingPublish);
        pendingPublish.clear();
        for (String payload : copy) {
            for (WebSocket ws : sockets.values()) {
                try {
                    ws.send(payload);
                } catch (Exception ignored) {
                }
            }
        }
    }

    public void subscribe(String subId, JSONObject filter) {
        try {
            JSONArray req = new JSONArray();
            req.put("REQ");
            req.put(subId);
            req.put(filter);
            subs.put(subId, req);
            String payload = req.toString();
            for (WebSocket ws : sockets.values()) ws.send(payload);
        } catch (Exception ignored) {
        }
    }

    public List<RelayState> details() {
        List<RelayState> out = new ArrayList<>();
        for (String url : urls) {
            out.add(new RelayState(url, states.getOrDefault(url, "off")));
        }
        return out;
    }

    public int openCount() {
        int n = 0;
        for (String s : states.values()) if ("on".equals(s)) n++;
        return n;
    }

    public int total() {
        return urls.size();
    }

    public boolean connecting() {
        for (String s : states.values()) if ("wait".equals(s)) return true;
        return false;
    }

    private void emitStatus() {
        Listener l = listener;
        if (l == null) return;
        int open = openCount();
        int total = total();
        boolean connecting = connecting();
        main.post(() -> l.onStatus(open, total, connecting));
    }

    private synchronized void disconnectSockets(boolean clearSubs) {
        running = false;
        generation++;
        for (WebSocket ws : sockets.values()) {
            try {
                ws.close(1000, "bye");
            } catch (Exception ignored) {
            }
        }
        sockets.clear();
        states.clear();
        if (clearSubs) {
            subs.clear();
            pendingPublish.clear();
        }
    }

    public synchronized void close() {
        disconnectSockets(true);
        urls.clear();
        emitStatus();
    }
}
