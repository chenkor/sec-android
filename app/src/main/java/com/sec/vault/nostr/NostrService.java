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
        /** Radios back. Allow a fresh discoverable prompt next offline session. */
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
            // Embedded Tor still booting. OnReady will connect.
            pushStatus();
        }
        startNetworkMonitor();
    }

    /**
     * Swap active identity without tearing down embedded Tor.
     * stop()+start() re-inits libtor in-process and aborts (hs_circuitmap_init).
     */
    public void switchIdentity(Identity identity) {
        if (identity == null) return;
        this.identity = identity;
        seen.clear();
        seenRumors.clear();
        stopBluetoothMesh();
        btMode.set(false);
        try {
            pool.close();
        } catch (Exception ignored) {
        }
        store.ensureSelfOnChannels(identity.pubHex);
        for (NostrEvent e : store.feed()) {
            if (e.id != null) {
                seen.add(e.id);
                seenRumors.add(e.id);
            }
        }
        for (LocalStore.ChatMessage m : store.inbox()) {
            if (m.id != null) seenRumors.add(m.id);
        }
        // Keep Tor / proxy as-is; only reopen relays for the new pubkey.
        if (!store.isTorEnabled() || pool.isProxyLive()) {
            pool.connect(store.relays());
            subscribeAll();
            pool.flushAll(store.outbox());
        }
        pushStatus();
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
        // Tor on ⇒ no clearnet sockets. Tor-only toggle is kept for UI/status only.
        boolean tor = store.isTorEnabled();
        pool.setTorEnabled(tor);
        pool.setTorOnly(tor || store.isTorOnly());
        if (!tor) {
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
                pool.setTorOnly(true);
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
                // Never fall back to clearnet. Stay dark until Tor recovers.
                pool.setTorBootstrapping(true);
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
            // already in BT mode. Still refresh status
            pushStatus();
            return;
        }
        for (UiListener l : ui) {
            l.onTransportAlert("Wi‑Fi and mobile data unavailable. Bluetooth P2P. Pair this phone with the PC in system Bluetooth settings if they are not linked yet.");
            l.onBluetoothSetupNeeded();
        }
        com.sec.vault.net.BtDebugLog.get().push("info", "mode",
                "entered Bluetooth fallback. Waiting for permissions / mesh start", null);
        // Mesh starts after Activity grants perms via startBluetoothMeshNow()
        pushStatus();
    }

    private void leaveBluetoothFallback() {
        if (!btMode.getAndSet(false)) return;
        stopBluetoothMesh();
        for (UiListener l : ui) {
            l.onTransportAlert("Network restored. Internet relays re-enabled.");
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
                    // Flush only small wraps. Skip voice-sized payloads on BT.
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
            pool.subscribe("sub-a", wraps);
            // No bulk kind-0 contact-list subscription. Use subscribePeerMeta.
        } catch (Exception ignored) {
        }
    }

    /** Fetch kind 0 for a single peer when opening their thread. */
    public void subscribePeerMeta(String peerPubHex) {
        if (peerPubHex == null || peerPubHex.length() != 64) return;
        try {
            JSONObject meta = new JSONObject();
            meta.put("kinds", new JSONArray().put(0));
            meta.put("authors", new JSONArray().put(peerPubHex.toLowerCase()));
            meta.put("limit", 5);
            pool.subscribe("sub-b", meta);
        } catch (Exception ignored) {
        }
    }

    /** Local-only display name. Does not publish kind 0. */
    public void setLocalDisplayName(String name) {
        store.setDisplayName(name == null ? "" : name.trim());
        for (UiListener l : ui) l.onProfileUpdated();
    }

    /**
     * Hands our name and picture to one contact over the encrypted DM channel, so a
     * profile reaches the people we paired with without ever going public on a relay.
     */
    public void sendProfileTo(String peerPubHex) throws Exception {
        if (identity == null || peerPubHex == null) return;
        if (peerPubHex.equalsIgnoreCase(identity.pubHex)) return;
        sendDmPayload(peerPubHex, profileCard(), "text", true);
    }

    /** Re-sends the card to every contact after the name or picture changes. */
    public int shareProfileWithContacts() {
        if (identity == null) return 0;
        String payload = profileCard();
        int sent = 0;
        for (LocalStore.Contact c : store.contacts()) {
            if (c == null || c.pubkey == null) continue;
            if (c.pubkey.equalsIgnoreCase(identity.pubHex)) continue;
            try {
                sendDmPayload(c.pubkey, payload, "text", true);
                sent++;
            } catch (Exception ignored) {
            }
        }
        return sent;
    }

    private String profileCard() {
        return MsgCodec.encodeProfile(store.getDisplayName(), store.shareableAvatarB64());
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
        publishChannelPost(content, categoryId, null);
    }

    public void publishChannelPost(String content, String categoryId, String roomId)
            throws Exception {
        if (!Channels.isValidId(categoryId)) {
            throw new IllegalArgumentException("Invalid channel");
        }
        if (!store.isChannelMember(categoryId)) {
            throw new IllegalArgumentException("You are not a member of this channel");
        }
        if (store.isChannelBanned(categoryId, identity.pubHex)) {
            throw new IllegalArgumentException("You are banned");
        }
        if (store.isChannelMuted(categoryId, identity.pubHex)) {
            throw new IllegalArgumentException("You are muted");
        }
        LocalStore.Room room = null;
        if (roomId != null && Channels.isValidId(roomId)) {
            room = store.channelRoom(categoryId, roomId);
        }
        if (room == null) {
            String def = store.defaultRoomId(categoryId);
            room = store.channelRoom(categoryId, def);
            if (room == null) room = new LocalStore.Room(Channels.DEFAULT_ID, "general");
        }
        // Only accepted members. Never blast all contacts.
        List<String> recipients = new ArrayList<>();
        for (String m : store.channelMembers(categoryId)) {
            if (m != null && m.length() == 64 && !m.equalsIgnoreCase(identity.pubHex)) {
                recipients.add(m);
            }
        }
        String channelName = store.channelTitle(categoryId);
        GiftWrap.Bundle bundle = GiftWrap.wrapAnnouncement(
                identity.privKey, content, categoryId, channelName,
                room.id, room.title, recipients);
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

    /** Staff/Admin: create a text room and notify members (desktop CR:add). */
    public LocalStore.Room createRoom(String serverId, String title) throws Exception {
        LocalStore.Room room = store.createRoom(serverId, title, identity.pubHex);
        String payload = MsgCodec.encodeChanRoomAdd(serverId, room.id, room.title);
        if (payload != null && !payload.isEmpty()) {
            for (String m : store.channelMembers(serverId)) {
                if (m == null || m.length() != 64 || m.equalsIgnoreCase(identity.pubHex)) continue;
                try {
                    sendDmPayload(m, payload, "text", true);
                } catch (Exception ignored) {
                }
            }
        }
        for (UiListener l : ui) l.onFeedUpdated();
        return room;
    }

    /** Invite a contact. They must accept before receiving posts. */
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
     * Leave this server on this device only. Staff must transfer ownership or delete.
     */
    public int leaveChannel(String categoryId) {
        int n = store.leaveChannel(categoryId, identity.pubHex);
        for (UiListener l : ui) l.onFeedUpdated();
        return n;
    }

    /**
     * Staff only: delete the server for everyone (broadcast) then wipe locally.
     */
    public int deleteServer(String categoryId) throws Exception {
        LocalStore.ChannelRec ch = store.channel(categoryId);
        if (ch == null) throw new IllegalArgumentException("Server not found");
        if (!store.isChannelStaff(categoryId, identity.pubHex)) {
            throw new IllegalArgumentException("Only the owner can delete this server");
        }
        List<String> members = store.channelMembers(categoryId);
        String payload = MsgCodec.encodeChanMod("delete", categoryId, identity.pubHex);
        if (payload != null && !payload.isEmpty()) {
            for (String m : members) {
                if (m == null || m.length() != 64 || m.equalsIgnoreCase(identity.pubHex)) continue;
                try {
                    sendDmPayload(m, payload, "text", true);
                } catch (Exception ignored) {
                }
            }
        }
        return deleteChannelLocal(categoryId);
    }

    /**
     * Staff only: hand ownership to another member and notify peers.
     */
    public void transferOwnership(String channelId, String newStaffPub) throws Exception {
        store.transferStaff(channelId, newStaffPub, identity.pubHex);
        String payload = MsgCodec.encodeChanMod("transfer", channelId, newStaffPub);
        String sync = store.encodeChannelSync(channelId);
        for (String m : store.channelMembers(channelId)) {
            if (m == null || m.length() != 64 || m.equalsIgnoreCase(identity.pubHex)) continue;
            try {
                if (payload != null && !payload.isEmpty()) {
                    sendDmPayload(m, payload, "text", true);
                }
                if (sync != null && !sync.isEmpty()) {
                    sendDmPayload(m, sync, "text", true);
                }
            } catch (Exception ignored) {
            }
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
        sendDmPayload(peerPubHex, text, "text", true, null);
    }

    /** Voice note. Never flooded over Bluetooth P2P (too large). */
    public void sendVoiceDm(String peerPubHex, byte[] audioBytes) throws Exception {
        if (audioBytes == null || audioBytes.length == 0) throw new IllegalArgumentException("Empty voice note");
        if (audioBytes.length > MsgCodec.MAX_VOICE_BYTES) {
            throw new IllegalArgumentException("Voice note too long (max ~12s)");
        }
        String payload = MsgCodec.encodeVoice(audioBytes);
        sendDmPayload(peerPubHex, payload, "voice", false, audioBytes);
    }

    /** Compact read receipt. Tiny, OK on BT. */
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
        return sendDmPayload(peerPubHex, payload, kind, allowBluetooth, null);
    }

    private String sendDmPayload(String peerPubHex, String payload, String kind,
                                 boolean allowBluetooth, byte[] voiceBytes) throws Exception {
        String peerRelay = contactRelay(peerPubHex);
        List<NostrEvent> wraps = GiftWrap.wrapDm(identity.privKey, peerPubHex, payload, peerRelay);
        boolean isReadCtrl = MsgCodec.parseRead(payload) != null;
        boolean isChanCtrl = MsgCodec.parseChanInvite(payload) != null
                || MsgCodec.parseChanAccept(payload) != null
                || MsgCodec.parseChanDecline(payload) != null
                || MsgCodec.parseChanMod(payload) != null
                || MsgCodec.parseChanSync(payload) != null
                || MsgCodec.parseChanRoomAdd(payload) != null;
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
            if ("voice".equals(kind) && voiceBytes != null && appCtx != null) {
                try {
                    java.io.File f = VoiceIo.saveVoice(appCtx, rumorId, voiceBytes, store.sessionKey());
                    m.audioPath = f.getAbsolutePath();
                } catch (Exception ignored) {
                }
            }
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
            java.security.SecureRandom sr = new java.security.SecureRandom();
            for (int i = 0; i < copy.size(); i++) {
                try {
                    Thread.sleep(400 + sr.nextInt(3800));
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    return;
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
            if (extras != null && !extras.isEmpty()) {
                // Peer relay hints only. Avoid fanning wraps to every public relay.
                pool.publishOnlyTo(e, extras);
            } else {
                pool.publish(e);
            }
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
        // Introduce ourselves; a failure here must not stop the contact being added.
        io.execute(() -> {
            try {
                sendProfileTo(pubHex);
            } catch (Exception ignored) {
            }
        });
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

                // Read receipt control. Update ticks, hide from chat list.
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

                // Profile card. Only ever trusted for the peer who sent it.
                String[] card = MsgCodec.parseProfile(rumor.content);
                if (card != null) {
                    if (!isOut) {
                        if (!card[0].isEmpty()) store.putPeerName(peer, card[0]);
                        store.putPeerAvatar(peer, card[1]);
                        main.post(() -> {
                            for (UiListener l : ui) {
                                l.onProfileUpdated();
                                l.onInboxUpdated();
                                l.onFeedUpdated();
                            }
                        });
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
                    if (!isOut) {
                        store.addChannelMember(accepted, peer);
                        // Desktop parity: push role/member sync back to the joiner.
                        String sync = store.encodeChannelSync(accepted);
                        if (sync != null && !sync.isEmpty()) {
                            try {
                                sendDmPayload(peer, sync, "text", true);
                            } catch (Exception ignored) {
                            }
                        }
                    }
                    main.post(() -> {
                        for (UiListener l : ui) l.onFeedUpdated();
                    });
                    return;
                }

                String declined = MsgCodec.parseChanDecline(rumor.content);
                if (declined != null) {
                    return;
                }

                MsgCodec.ChanSync sync = MsgCodec.parseChanSync(rumor.content);
                if (sync != null) {
                    if (!isOut) store.applyChanSync(sync, peer);
                    main.post(() -> {
                        for (UiListener l : ui) l.onFeedUpdated();
                    });
                    return;
                }

                MsgCodec.ChanMod mod = MsgCodec.parseChanMod(rumor.content);
                if (mod != null) {
                    if (!isOut) {
                        store.applyChanMod(mod, peer, identity.pubHex);
                    }
                    main.post(() -> {
                        for (UiListener l : ui) l.onFeedUpdated();
                    });
                    return;
                }

                MsgCodec.ChanRoomAdd roomAdd = MsgCodec.parseChanRoomAdd(rumor.content);
                if (roomAdd != null) {
                    if (!isOut) store.applyChanRoomAdd(roomAdd, peer);
                    main.post(() -> {
                        for (UiListener l : ui) l.onFeedUpdated();
                    });
                    return;
                }

                // Never surface unknown/known control frames as chat bubbles.
                if (MsgCodec.isControl(rumor.content)) {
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
                            m.audioPath = VoiceIo.saveVoice(appCtx, rumor.id, voice, store.sessionKey())
                                   .getAbsolutePath();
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
