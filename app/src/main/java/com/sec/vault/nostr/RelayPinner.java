package com.sec.vault.nostr;

import android.util.Base64;

import com.sec.vault.data.LocalStore;

import java.security.MessageDigest;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSession;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

import okhttp3.CertificatePinner;
import okhttp3.OkHttpClient;

/**
 * TOFU certificate pinning for relay hosts.
 * First successful trust stores SPKI SHA-256; later mismatches fail closed.
 */
public final class RelayPinner {
    private final LocalStore store;

    public RelayPinner(LocalStore store) {
        this.store = store;
    }

    public void apply(OkHttpClient.Builder builder) {
        if (!store.isPinningEnabled()) return;

        Map<String, String> pins = store.relayPins();
        if (!pins.isEmpty()) {
            CertificatePinner.Builder pb = new CertificatePinner.Builder();
            for (Map.Entry<String, String> e : pins.entrySet()) {
                if (e.getKey() != null && e.getValue() != null && !e.getValue().isEmpty()) {
                    pb.add(e.getKey(), "sha256/" + e.getValue());
                }
            }
            builder.certificatePinner(pb.build());
        }

        builder.hostnameVerifier((hostname, session) -> {
            if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(hostname, session)) {
                return false;
            }
            return learnOrVerify(hostname, session);
        });
    }

    private boolean learnOrVerify(String hostname, SSLSession session) {
        if (hostname == null || hostname.isEmpty()) return true;
        try {
            Certificate[] certs = session.getPeerCertificates();
            if (certs == null || certs.length == 0) return false;
            String pin = spkiSha256((X509Certificate) certs[0]);
            String stored = store.relayPins().get(hostname.toLowerCase());
            if (stored == null || stored.isEmpty()) {
                store.putRelayPin(hostname.toLowerCase(), pin);
                return true;
            }
            return stored.equals(pin);
        } catch (Exception e) {
            return false;
        }
    }

    public static String hostOf(String wssUrl) {
        if (wssUrl == null) return "";
        try {
            String s = wssUrl.trim();
            if (s.startsWith("wss://")) s = s.substring(6);
            else if (s.startsWith("ws://")) s = s.substring(5);
            int slash = s.indexOf('/');
            if (slash >= 0) s = s.substring(0, slash);
            int colon = s.indexOf(':');
            if (colon >= 0) s = s.substring(0, colon);
            return s.toLowerCase();
        } catch (Exception e) {
            return "";
        }
    }

    public static String spkiSha256(X509Certificate cert) throws Exception {
        byte[] spki = cert.getPublicKey().getEncoded();
        byte[] hash = MessageDigest.getInstance("SHA-256").digest(spki);
        return Base64.encodeToString(hash, Base64.NO_WRAP);
    }

    public List<String> statusLines(List<String> relayUrls) {
        Map<String, String> pins = store.relayPins();
        List<String> out = new ArrayList<>();
        Map<String, Boolean> seen = new LinkedHashMap<>();
        for (String url : relayUrls) {
            String host = hostOf(url);
            if (host.isEmpty() || seen.containsKey(host)) continue;
            seen.put(host, true);
            out.add(host + (pins.containsKey(host) ? " · épinglé" : " · TOFU"));
        }
        return out;
    }
}
