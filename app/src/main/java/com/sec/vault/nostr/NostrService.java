package com.sec.vault.nostr;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import com.sec.vault.crypto.Identity;
import com.sec.vault.data.LocalStore;
import com.sec.vault.net.BluetoothMesh;
import com.sec.vault.net.EmbeddedTor;
import com.sec.vault.net.NetworkMonitor;
import com.sec.vault.net.VoiceIo;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

public final class NostrService implements RelayPool.Listener {
    /** Gift-wrap ciphertext above this stays off Bluetooth mesh. */
    private static final int BT_MAX_CONTENT = 3000;

    public interface UiListener {
        void onFeedUpdated();
        void onInboxUpdated();
        void onStatus(String label, String kind);
        void onRelaysChanged();
        default void onProfileUpdated() {}
        /** Offline radios → Bluetooth P2P (or permission / adapter issues). */
        default void onTransportAlert(String message) {}
        /** Ask Activity to request BT perms + discoverable (once). */
        default void onBluetoothSetupNeeded() {}
        /** Radios back — allow a fresh discoverable prompt next offline session. */
        default void onBluetoothModeEnded() {}
    }

    private final LocalStore store;
    private final RelayPool pool = new RelayPool();
    private final Set<String> seen = new HashSet<>();
    private final Set<String> seenRumors = new HashSet<>();
    private final List<UiListener> ui = new CopyOnWriteArrayList<>();
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Random rnd = new Random();
    private final AtomicBoolean btMode = new AtomicBoolean(false);

    private Context appCtx;
    private NetworkMonitor networkMonitor;
    private BluetoothMesh bluetoothMesh;
    private EmbeddedTor embeddedTor;
    private Identity identity;
    private int btPeers;
    private int relayOpen;
    private int relayTotal;
    private boolean relayConnecting;
    private boolean radiosUp = true;
    private String torPhase = "";

    public NostrService(LocalStore store) {
        this.store = store;
        pool.setListener(this);
        pool.setPinner(new RelayPinner(store));
    }

    public void attach(Context context) {
        this.appCtx = context.getApplicationContext();
        this.embeddedTor = new EmbeddedTor(appCtx);
    }

    public void addUiListener(UiListener l) { ui.add(l); }
    public void removeUiListener(UiListener l) { ui.remove(l); }

    public void notifyInboxUpdated() {
        main.post(() -> {
            for (UiListener l : ui) l.onInboxUpdated();
        });
    }

    public void notifyFeedUpdated() {
        main.post(() -> {
            for (UiListener l : ui) l.onFeedUpdated();
        });
    }

    public RelayPool pool() { return pool; }
    public Identity identity() { return identity; }
    public boolean isBluetoothMode() { return btMode.get(); }

    public boolean isBluetoothMeshRunning() {
        return bluetoothMesh != null && bluetoothMesh.isRunning();
    }

    public void start(Identity identity) {
        this.identity = identity;
        seen.clear();
        seenRumors.clear();
        store.ensureSelfOnChannels(identity.pubHex);
        for (NostrEvent e : store.feed()) {
            if (e.id != null) {
                seen.add(e.id);
                seenRumors.add(e.id);
            }
        }
        for (LocalStore.ChatMessage m : store.inbox()) if (m.id != null) seenRumors.add(m.id);
        applyNetworkPrefs();
        if (!store.isTorEnabled() || pool.isProxyLive()) {
            pool.connect(store.relays());
            subscribeAll();
            pool.flushAll(store.outbox());
        } else {
            // Embedded Tor still booting — onReady will connect.
            pushStatus();
        }
        startNetworkMonitor();
    }

    public void stop() {
        stopNetworkMonitor();
        stopBluetoothMesh();
        if (embeddedTor != null) embeddedTor.stop();
        pool.clearProxy();
        pool.close();
        identity = null;
        btMode.set(false);
        radiosUp = true;
        torPhase = "";
    }

    public void applyNetworkPrefs() {
        pool.setTorOnly(store.isTorOnly());
        pool.setTorEnabled(store.isTorEnabled());
        if (!store.isTorEnabled()) {
            torPhase = "";
            pool.setTorBootstrapping(false);
            if (embeddedTor != null) embeddedTor.stop();
            pool.clearProxy();
            return;
        }
        if (embeddedTor != null && embeddedTor.isReady()) {
            pool.setTorBootstrapping(false);
            pool.setEmbeddedProxy(embeddedTor.httpPort(), embeddedTor.socksPort());
            torPhase = "";
            return;
        }
        // Wait for in-app Tor before opening sockets (especially tor-only).
        pool.setTorBootstrapping(true);
        pool.clearProxy();
        torPhase = "bootstrap";
        ensureEmbeddedTor();
    }

    private void ensureEmbeddedTor() {
        if (appCtx == null) return;
        if (embeddedTor == null) embeddedTor = new EmbeddedTor(appCtx);
        embeddedTor.start(new EmbeddedTor.Listener() {
            @Override
            public void onBootstrap(String status) {
                torPhase = status == null ? "bootstrap" : status.toLowerCase();
                pushStatus();
            }

            @Override
            public void onReady(int httpPort, int socksPort) {
                if (!store.isTorEnabled()) return;
                pool.setTorEnabled(true);
                pool.setTorOnly(store.isTorOnly());
                pool.setEmbeddedProxy(httpPort, socksPort);
                torPhase = "";
                if (identity != null) {
                    pool.connect(store.relays());
                    subscribeAll();
                    pool.flushAll(store.outbox());
                }
                pushStatus();
            }

            @Override
            public void onOff() {
                pool.setEmbeddedProxy(0, 0);
                if (store.isTorEnabled()) {
                    torPhase = "off";
                    pool.setTorBootstrapping(true);
                }
                pushStatus();
            }

            @Override
            public void onError(String message) {
                torPhase = "error";
                if (store.isTorOnly()) {
                    pool.setTorBootstrapping(true);
                } else if (identity != null) {
                    // Soft fail: keep chatting clearnet if Tor-only is off.
                    pool.setTorBootstrapping(false);
                    pool.clearProxy();
                    pool.connect(store.relays());
                    subscribeAll();
                    pool.flushAll(store.outbox());
                }
                pushStatus();
                for (UiListener l : ui) {
                    l.onTransportAlert(message == null ? "Built-in Tor error" : message);
                }
            }
        });
    }

    private void startNetworkMonitor() {
        if (appCtx == null) return;
        stopNetworkMonitor();
        networkMonitor = new NetworkMonitor(appCtx, up -> {
            radiosUp = up;
            if (!up) {
                enterBluetoothFallback();
            } else {
                leaveBluetoothFallback();
            }
            pushStatus();
        });
        networkMonitor.start();
        radiosUp = networkMonitor.isWifiOrCellUp();
        if (!radiosUp) enterBluetoothFallback();
    }

    private void stopNetworkMonitor() {
        if (networkMonitor != null) {
            networkMonitor.stop();
            networkMonitor = null;
        }
    }

    private void enterBluetoothFallback() {
        if (identity == null || appCtx == null) return;
        if (btMode.getAndSet(true)) {
            // already in BT mode — still refresh status
            pushStatus();
            return;
        }
        for (UiListener l : ui) {
            l.onTransportAlert("Wi‑Fi and mobile data unavailable — switching to Bluetooth P2P (each device is a server).");
            l.onBluetoothSetupNeeded();
        }
        // Mesh starts after Activity grants perms via startBluetoothMeshNow()
        pushStatus();
    }

    private void leaveBluetoothFallback() {
        if (!btMode.getAndSet(false)) return;
        stopBluetoothMesh();
        for (UiListener l : ui) {
            l.onTransportAlert("Network restored — Internet relays re-enabled.");
            l.onBluetoothModeEnded();
        }
        reconnect();
        pushStatus();
    }

    /** Called by MainActivity after BT permissions / discoverable. */
    public void startBluetoothMeshNow() {
        if (identity == null || appCtx == null) return;
        if (!btMode.get() && radiosUp) return;
        btMode.set(true);
        if (bluetoothMesh != null && bluetoothMesh.isRunning()) return;
        stopBluetoothMesh();
        bluetoothMesh = new BluetoothMesh(appCtx, new BluetoothMesh.Listener() {
            @Override
            public void onPeerEvent(NostrEvent event) {
                onEvent(event, "bluetooth");
            }

            @Override
            public void onMeshStatus(int peers) {
                btPeers = peers;
                pushStatus();
                if (peers > 0) {
                    // Flush only small wraps — skip voice-sized payloads on BT.
                    for (NostrEvent e : store.outbox()) {
                        if (!fitsBluetooth(e)) continue;
                        bluetoothMesh.broadcast(e);
                    }
                }
            }

            @Override
            public void onMeshError(String message) {
                for (UiListener l : ui) l.onTransportAlert(message);
                pushStatus();
            }
        });
        bluetoothMesh.start();
        pushStatus();
    }

    private void stopBluetoothMesh() {
        if (bluetoothMesh != null) {
            bluetoothMesh.stop();
            bluetoothMesh = null;
        }
        btPeers = 0;
    }

    private void subscribeAll() {
        if (identity == null) return;
        try {
            String my = identity.pubHex == null ? "" : identity.pubHex.toLowerCase();
            JSONObject wraps = new JSONObject();
            wraps.put("kinds", new JSONArray().put(GiftWrap.KIND_WRAP));
            wraps.put("#p", new JSONArray().put(my));
            wraps.put("limit", 200);
            pool.subscribe("sec-wrap", wraps);

            JSONArray authors = new JSONArray().put(identity.pubHex);
            for (LocalStore.Contact c : store.contacts()) {
                if (c.pubkey != null) authors.put(c.pubkey);
            }
            JSONObject meta = new JSONObject();
            meta.put("kinds", new JSONArray().put(0));
            meta.put("authors", authors);
            meta.put("limit", 100);
            pool.subscribe("sec-meta", meta);
        } catch (Exception ignored) {
        }
    }

    public void publishProfile(String name) throws Exception {
        String n = name == null ? "" : name.trim();
        store.setDisplayName(n);
        NostrEvent e = NostrEvent.signMetadata(identity.privKey, n);
        dispatch(e);
        store.pushOutbox(e);
        seen.add(e.id);
        for (UiListener l : ui) l.onProfileUpdated();
    }

    public void publishAnnouncement(String content) throws Exception {
        publishChannelPost(content, Channels.DEFAULT_ID);
    }

    public void publishChannelPost(String content, String categoryId) throws Exception {
        if (!Channels.isValidId(categoryId)) {
            throw new IllegalArgumentException("Invalid channel");
        }
        if (!store.isChannelMember(categoryId)) {
            throw new IllegalArgumentException("You are not a member of this channel");
        }
        // Only accepted members — never blast all contacts.
        List<String> recipients = new ArrayList<>();
        for (String m : store.channelMembers(categoryId)) {
            if (m != null && m.length() == 64 && !m.equalsIgnoreCase(identity.pubHex)) {
                recipients.add(m);
            }
        }
        String channelName = store.channelTitle(categoryId);
        GiftWrap.Bundle bundle = GiftWrap.wrapAnnouncement(
                identity.privKey, content, categoryId, channelName, recipients);
        store.addFeed(bundle.rumor);
        seenRumors.add(bundle.rumor.id);
        for (NostrEvent w : bundle.wraps) {
            seen.add(w.id);
            store.pushOutbox(w);
        }
        for (UiListener l : ui) l.onFeedUpdated();
        publishJittered(bundle.wraps, contactRelayHints(recipients));
    }

    /** Create an empty private channel (only you). Invite others explicitly. */
    public LocalStore.ChannelRec createChannel(String title) {
        LocalStore.ChannelRec rec = store.createChannel(title, identity.pubHex);
        for (UiListener l : ui) l.onFeedUpdated();
        return rec;
    }

    /** Invite a contact — they must accept before receiving posts. */
    public void inviteToChannel(String channelId, String peerPubHex) throws Exception {
        LocalStore.ChannelRec ch = store.channel(channelId);
        if (ch == null) throw new IllegalArgumentException("Channel not found");
        if (peerPubHex == null || peerPubHex.length() != 64) {
            throw new IllegalArgumentException("Invalid contact");
        }
        if (peerPubHex.equalsIgnoreCase(identity.pubHex)) {
            throw new IllegalArgumentException("That's you");
        }
        for (String m : store.channelMembers(channelId)) {
            if (peerPubHex.equalsIgnoreCase(m)) {
                throw new IllegalArgumentException("Already a member");
            }
        }
        String payload = MsgCodec.encodeChanInvite(ch.id, ch.title);
        sendDmPayload(peerPubHex, payload, "text", true);
    }

    public void acceptChannelInvite(String channelId) throws Exception {
        LocalStore.ChanInvite inv = null;
        for (LocalStore.ChanInvite i : store.pendingInvites()) {
            if (i != null && channelId.equals(i.id)) {
                inv = i;
                break;
            }
        }
        if (inv == null) throw new IllegalArgumentException("Invite not found");
        store.joinChannel(inv.id, inv.title, identity.pubHex, inv.fromPub);
        store.removeInvite(channelId);
        sendDmPayload(inv.fromPub, MsgCodec.encodeChanAccept(channelId), "text", true);
        for (UiListener l : ui) l.onFeedUpdated();
    }

    public void declineChannelInvite(String channelId) throws Exception {
        LocalStore.ChanInvite inv = null;
        for (LocalStore.ChanInvite i : store.pendingInvites()) {
            if (i != null && channelId.equals(i.id)) {
                inv = i;
                break;
            }
        }
        store.removeInvite(channelId);
        if (inv != null && inv.fromPub != null) {
            sendDmPayload(inv.fromPub, MsgCodec.encodeChanDecline(channelId), "text", true);
        }
        for (UiListener l : ui) l.onFeedUpdated();
    }

    /**
     * Leave / wipe this channel on this device only.
     * Relays / other peers are untouched; no delete event is published.
     */
    public int deleteChannelLocal(String categoryId) {
        int n = store.deleteChannelLocal(categoryId);
        for (UiListener l : ui) l.onFeedUpdated();
        return n;
    }

    public void sendDm(String peerPubHex, String text) throws Exception {
        sendDmPayload(peerPubHex, text, "text", true);
    }

    /** Voice note — never flooded over Bluetooth P2P (too large). */
    public void sendVoiceDm(String peerPubHex, byte[] aacBytes) throws Exception {
        if (aacBytes == null || aacBytes.length == 0) throw new IllegalArgumentException("Empty voice note");
        if (aacBytes.length > MsgCodec.MAX_VOICE_BYTES) {
            throw new IllegalArgumentException("Voice note too long (max ~12s)");
        }
        String payload = MsgCodec.encodeVoice(aacBytes);
        String rumorId = sendDmPayload(peerPubHex, payload, "voice", false);
        if (appCtx != null && rumorId != null) {
            try {
                java.io.File f = VoiceIo.saveVoice(appCtx, rumorId, aacBytes);
                LocalStore.ChatMessage patch = new LocalStore.ChatMessage();
                patch.id = rumorId;
                patch.audioPath = f.getAbsolutePath();
                patch.text = "Audio";
                store.updateMessage(patch);
            } catch (Exception ignored) {
            }
        }
        for (UiListener l : ui) l.onInboxUpdated();
    }

    /** Compact read receipt — tiny, OK on BT. */
    public void sendReadReceipt(String peerPubHex) {
        if (identity == null || peerPubHex == null) return;
        long latest = store.latestInboundTs(peerPubHex);
        if (latest <= 0) return;
        if (latest <= store.lastReadReceiptSent(peerPubHex)) return;
        try {
            String payload = MsgCodec.encodeRead(latest);
            String peerRelay = contactRelay(peerPubHex);
            List<NostrEvent> wraps = GiftWrap.wrapDm(identity.privKey, peerPubHex, payload, peerRelay);
            for (NostrEvent w : wraps) seen.add(w.id);
            store.setLastReadReceiptSent(peerPubHex, latest);
            List<String> extras = new ArrayList<>();
            if (peerRelay != null) extras.add(peerRelay);
            io.execute(() -> {
                for (NostrEvent e : wraps) dispatch(e, extras, true);
            });
        } catch (Exception ignored) {
        }
    }

    private String sendDmPayload(String peerPubHex, String payload, String kind,
                                 boolean allowBluetooth) throws Exception {
        String peerRelay = contactRelay(peerPubHex);
        List<NostrEvent> wraps = GiftWrap.wrapDm(identity.privKey, peerPubHex, payload, peerRelay);
        boolean isReadCtrl = MsgCodec.parseRead(payload) != null;
        boolean isChanCtrl = MsgCodec.parseChanInvite(payload) != null
                || MsgCodec.parseChanAccept(payload) != null
                || MsgCodec.parseChanDecline(payload) != null;
        for (NostrEvent w : wraps) {
            seen.add(w.id);
            // Persist invites/accepts; skip ephemeral read receipts.
            if (!isReadCtrl) store.pushOutbox(w);
        }
        String rumorId;
        long rumorTs = System.currentTimeMillis();
        if (wraps.isEmpty()) {
            rumorId = "local-" + rumorTs;
        } else {
            // Recipient wrap is first; self-copy is unwrap-able with our key.
            NostrEvent rumor = null;
            for (int i = wraps.size() - 1; i >= 0; i--) {
                try {
                    rumor = GiftWrap.unwrap(identity.privKey, wraps.get(i));
                    break;
                } catch (Exception ignored) {
                }
            }
            if (rumor == null) {
                rumorId = "local-" + rumorTs;
            } else {
                rumorId = rumor.id;
                if (rumor.createdAt > 0) rumorTs = rumor.createdAt * 1000L;
            }
        }
        seenRumors.add(rumorId);
        if (!MsgCodec.isControl(payload)) {
            LocalStore.ChatMessage m = new LocalStore.ChatMessage();
            m.id = rumorId;
            m.peer = peerPubHex;
            m.kind = kind;
            m.text = "voice".equals(kind) ? "Audio" : payload;
            m.ts = rumorTs;
            m.direction = "out";
            m.status = "sent";
            store.addMessage(m);
            LocalStore.Contact c = new LocalStore.Contact();
            c.pubkey = peerPubHex;
            c.npub = Bech32.encode("npub", Hex.decode(peerPubHex));
            c.lastText = m.text;
            c.lastTs = m.ts;
            store.upsertContact(c);
            for (UiListener l : ui) l.onInboxUpdated();
        } else if (isChanCtrl) {
            for (UiListener l : ui) l.onFeedUpdated();
        }
        List<String> extras = new ArrayList<>();
        if (peerRelay != null) extras.add(peerRelay);
        boolean bt = allowBluetooth && !MsgCodec.isOversizedForBluetooth(payload);
        publishJittered(wraps, extras, bt);
        return rumorId;
    }

    private String contactRelay(String peerPubHex) {
        for (LocalStore.Contact c : store.contacts()) {
            if (peerPubHex != null && peerPubHex.equalsIgnoreCase(c.pubkey)
                    && c.relayUrl != null && !c.relayUrl.trim().isEmpty()) {
                return c.relayUrl.trim();
            }
        }
        return null;
    }

    private List<String> contactRelayHints(List<String> pubkeys) {
        List<String> out = new ArrayList<>();
        for (String pk : pubkeys) {
            String r = contactRelay(pk);
            if (r != null && !out.contains(r)) out.add(r);
        }
        return out;
    }

    private void publishJittered(List<NostrEvent> events, List<String> extraRelays) {
        publishJittered(events, extraRelays, true);
    }

    private void publishJittered(List<NostrEvent> events, List<String> extraRelays, boolean allowBluetooth) {
        final List<NostrEvent> copy = new ArrayList<>(events);
        final List<String> extras = extraRelays == null ? new ArrayList<>() : new ArrayList<>(extraRelays);
        final boolean bt = allowBluetooth;
        io.execute(() -> {
            for (int i = 0; i < copy.size(); i++) {
                // First event (recipient wrap) goes out immediately.
                if (i > 0) {
                    try {
                        Thread.sleep(250 + rnd.nextInt(1600));
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
                dispatch(copy.get(i), extras, bt);
            }
        });
    }

    private void dispatch(NostrEvent e) {
        dispatch(e, null, true);
    }

    private void dispatch(NostrEvent e, List<String> extras, boolean allowBluetooth) {
        // Never push bulky frames on BT mesh (voice / large ciphertext).
        if (allowBluetooth && fitsBluetooth(e) && bluetoothMesh != null && bluetoothMesh.isRunning()) {
            bluetoothMesh.broadcast(e);
        }
        if (radiosUp) {
            if (extras == null || extras.isEmpty()) pool.publish(e);
            else pool.publishAlsoTo(e, extras);
        } else if (!allowBluetooth) {
            // Offline + voice: stay in outbox until radios return (flushAll).
        }
    }

    private static boolean fitsBluetooth(NostrEvent e) {
        return e != null && (e.content == null || e.content.length() <= BT_MAX_CONTENT);
    }

    public String addContactFromNpub(String raw) throws Exception {
        String s = raw.trim();
        if (s.startsWith("nostr:")) s = s.substring(6);
        byte[] pub;
        String npub;
        if (s.startsWith("npub")) {
            pub = Bech32.decode(s);
            npub = s.contains("1") ? s : Bech32.encode("npub", pub);
        } else {
            pub = Hex.decode(s);
            npub = Bech32.encode("npub", pub);
        }
        String pubHex = Hex.encode(pub);
        if (pubHex.equals(identity.pubHex)) throw new IllegalArgumentException("That's your own QR");
        LocalStore.Contact c = new LocalStore.Contact();
        c.pubkey = pubHex;
        c.npub = npub;
        c.addedAt = System.currentTimeMillis();
        store.upsertContact(c);
        subscribeAll();
        for (UiListener l : ui) l.onInboxUpdated();
        return pubHex;
    }

    @Override
    public void onEvent(NostrEvent event, String fromUrl) {
        if (event.id != null && !seen.add(event.id)) return;
        // Relay → BT bridge: only tiny frames (never voice-sized wraps).
        if (bluetoothMesh != null && bluetoothMesh.isRunning()
                && !"bluetooth".equals(fromUrl) && fitsBluetooth(event)) {
            bluetoothMesh.broadcast(event);
        }
        if (event.kind == 0) {
            try {
                JSONObject meta = new JSONObject(event.content);
                String name = meta.optString("display_name", meta.optString("name", ""));
                if (!name.isEmpty()) {
                    store.putPeerName(event.pubkey, name);
                    for (UiListener l : ui) {
                        l.onProfileUpdated();
                        l.onFeedUpdated();
                        l.onInboxUpdated();
                    }
                }
            } catch (Exception ignored) {
            }
            return;
        }
        if (event.kind == GiftWrap.KIND_WRAP && identity != null) {
            handleGiftWrap(event);
        }
    }

    private void handleGiftWrap(NostrEvent wrap) {
        try {
            NostrEvent rumor = GiftWrap.unwrap(identity.privKey, wrap);
            if (rumor.id != null && !seenRumors.add(rumor.id)) return;

            if (rumor.kind == GiftWrap.KIND_ANNOUNCE) {
                if (store.isFeedPurged(rumor.id)) return;
                String cat = Channels.categoryOf(rumor);
                // Invite-only: ignore posts for channels we never joined.
                if (!store.isChannelMember(cat)) return;
                store.addFeed(rumor);
                main.post(() -> {
                    for (UiListener l : ui) l.onFeedUpdated();
                });
                return;
            }

            if (rumor.kind == GiftWrap.KIND_DM) {
                String my = identity.pubHex == null ? "" : identity.pubHex.toLowerCase();
                String rumorPub = rumor.pubkey == null ? "" : rumor.pubkey.toLowerCase();
                boolean isOut = my.equals(rumorPub);
                String peer;
                if (isOut) {
                    peer = null;
                    for (String p : rumor.allTags("p")) {
                        if (p != null && !my.equals(p.toLowerCase())) {
                            peer = p.toLowerCase();
                            break;
                        }
                    }
                } else {
                    peer = rumorPub;
                }
                if (peer == null) return;

                // Read receipt control — update ticks, hide from chat list.
                Long readTs = MsgCodec.parseRead(rumor.content);
                if (readTs != null) {
                    if (!isOut) {
                        int n = store.markOutboundReadUntil(peer, readTs);
                        if (n > 0) {
                            main.post(() -> {
                                for (UiListener l : ui) l.onInboxUpdated();
                            });
                        }
                    }
                    return;
                }

                String[] invite = MsgCodec.parseChanInvite(rumor.content);
                if (invite != null) {
                    if (!isOut && store.channel(invite[0]) == null) {
                        LocalStore.ChanInvite ci = new LocalStore.ChanInvite();
                        ci.id = invite[0];
                        ci.title = invite[1];
                        ci.fromPub = peer;
                        ci.ts = rumor.createdAt > 0
                                ? rumor.createdAt * 1000L
                                : System.currentTimeMillis();
                        store.putInvite(ci);
                        main.post(() -> {
                            for (UiListener l : ui) l.onFeedUpdated();
                        });
                    }
                    return;
                }

                String accepted = MsgCodec.parseChanAccept(rumor.content);
                if (accepted != null) {
                    if (!isOut) store.addChannelMember(accepted, peer);
                    main.post(() -> {
                        for (UiListener l : ui) l.onFeedUpdated();
                    });
                    return;
                }

                String declined = MsgCodec.parseChanDecline(rumor.content);
                if (declined != null) {
                    return;
                }

                LocalStore.ChatMessage m = new LocalStore.ChatMessage();
                m.id = rumor.id;
                m.peer = peer;
                m.ts = rumor.createdAt * 1000L;
                m.direction = isOut ? "out" : "in";
                m.status = isOut ? "sent" : null;

                byte[] voice = MsgCodec.parseVoice(rumor.content);
                if (voice != null) {
                    m.kind = "voice";
                    m.text = "Audio";
                    if (appCtx != null) {
                        try {
                            m.audioPath = VoiceIo.saveVoice(appCtx, rumor.id, voice).getAbsolutePath();
                        } catch (Exception ignored) {
                        }
                    }
                } else {
                    m.kind = "text";
                    m.text = rumor.content;
                }

                store.addMessage(m);
                LocalStore.Contact c = new LocalStore.Contact();
                c.pubkey = peer;
                c.npub = Bech32.encode("npub", Hex.decode(peer));
                c.lastText = m.text;
                c.lastTs = m.ts;
                store.upsertContact(c);
                main.post(() -> {
                    for (UiListener l : ui) l.onInboxUpdated();
                });
            }
        } catch (Exception ignored) {
        }
    }

    @Override
    public void onStatus(int open, int total, boolean connecting) {
        relayOpen = open;
        relayTotal = total;
        relayConnecting = connecting;
        if (open > 0) pool.flushAll(store.outbox());
        pushStatus();
    }

    private void pushStatus() {
        String label;
        String kind;
        if (btMode.get() || !radiosUp) {
            if (btPeers > 0) {
                label = "BT P2P · " + btPeers;
                kind = "on";
            } else if (bluetoothMesh != null && bluetoothMesh.isRunning()) {
                label = "BT P2P…";
                kind = "wait";
            } else {
                label = "Offline · BT";
                kind = "off";
            }
        } else if (store.isTorEnabled()) {
            if (!pool.isProxyLive()) {
                if ("error".equals(torPhase)) {
                    label = "Tor error";
                    kind = "off";
                } else {
                    label = "Tor…";
                    kind = "wait";
                }
            } else if (relayOpen > 0) {
                label = "Tor · " + relayOpen;
                kind = "on";
            } else if (relayConnecting || relayTotal > 0) {
                label = "Tor · …";
                kind = "wait";
            } else {
                label = "Tor · 0";
                kind = "off";
            }
        } else if (relayOpen > 0) {
            label = "P2P · " + relayOpen;
            kind = "on";
        } else if (relayConnecting || relayTotal > 0) {
            label = "Connecting…";
            kind = "wait";
        } else {
            label = "Offline";
            kind = "off";
        }
        for (UiListener l : ui) {
            l.onStatus(label, kind);
            l.onRelaysChanged();
        }
    }

    public void reconnect() {
        if (identity == null) return;
        applyNetworkPrefs();
        // If Tor is still booting, connect() is a no-op for tor-only; onReady will connect.
        if (store.isTorEnabled() && !pool.isProxyLive()) {
            pushStatus();
            return;
        }
        pool.connect(store.relays());
        subscribeAll();
        pool.flushAll(store.outbox());
    }
}
