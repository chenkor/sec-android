package com.sec.vault.ui;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextPaint;
import android.text.method.LinkMovementMethod;
import android.text.style.ClickableSpan;
import android.text.util.Linkify;
import android.util.LruCache;
import android.view.View;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;

import com.sec.vault.R;
import com.sec.vault.SecApp;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/**
 * Linkify message text + optional image / link card embeds.
 */
final class BubbleUi {
    private static final Pattern URL_IN_TEXT = Pattern.compile(
            "(?i)\\b((?:https?://|www\\.)[\\w\\-._~:/?#\\[\\]@!$&'()*+,;=%]+)");
    private static final Pattern IMAGE_EXT = Pattern.compile(
            "(?i)\\.(?:png|jpe?g|gif|webp|avif)(?:\\?.*)?$");
    private static final int MAX_BYTES = 2_500_000;
    private static final ExecutorService IO = Executors.newFixedThreadPool(2);
    private static final LruCache<String, Bitmap> CACHE = new LruCache<>(12) {
        @Override protected int sizeOf(String key, Bitmap value) {
            return Math.max(1, value.getByteCount() / 1024);
        }
    };

    private BubbleUi() {}

    static void clearCache() {
        CACHE.evictAll();
    }

    static void bind(
            TextView text,
            View embedRoot,
            ImageView embedImage,
            View embedCard,
            TextView embedHost,
            TextView embedPath,
            String content
    ) {
        String raw = content == null ? "" : content;
        List<String> urls = extractUrls(raw);
        applyLinkedText(text, raw, urls);

        if (embedRoot == null) return;
        embedRoot.setVisibility(View.GONE);
        if (embedImage != null) {
            embedImage.setVisibility(View.GONE);
            embedImage.setImageDrawable(null);
            embedImage.setTag(R.id.embedImage, null);
        }
        if (embedCard != null) embedCard.setVisibility(View.GONE);

        if (urls.isEmpty()) return;

        String primary = urls.get(0);
        String normalized = normalizeUrl(primary);
        embedRoot.setVisibility(View.VISIBLE);

        if (isImageUrl(normalized)) {
            if (embedCard != null) embedCard.setVisibility(View.GONE);
            if (embedImage != null) {
                embedImage.setVisibility(View.VISIBLE);
                embedImage.setOnClickListener(v -> openUrl(v, normalized));
                loadImage(embedImage, normalized);
            }
        } else {
            if (embedImage != null) embedImage.setVisibility(View.GONE);
            if (embedCard != null) {
                embedCard.setVisibility(View.VISIBLE);
                Uri uri = Uri.parse(normalized);
                String host = uri.getHost() == null ? normalized : uri.getHost().replace("www.", "");
                String path = uri.getPath();
                if (path == null || path.isEmpty() || "/".equals(path)) {
                    path = uri.getQuery() != null ? "?" + uri.getQuery() : "";
                }
                if (embedHost != null) embedHost.setText(host);
                if (embedPath != null) {
                    String q = uri.getEncodedQuery();
                    String shown = path;
                    if (q != null && !q.isEmpty()) shown = path + (path.contains("?") ? "&" : "?") + q;
                    if (shown.length() > 64) shown = shown.substring(0, 61) + "…";
                    embedPath.setText(shown.isEmpty() ? normalized : shown);
                    embedPath.setVisibility(shown.isEmpty() ? View.GONE : View.VISIBLE);
                }
                View.OnClickListener open = v -> openUrl(v, normalized);
                embedCard.setOnClickListener(open);
                if (embedHost != null) embedHost.setOnClickListener(open);
                if (embedPath != null) embedPath.setOnClickListener(open);
            }
        }
    }

    private static void applyLinkedText(TextView text, String raw, List<String> urls) {
        int accent = ContextCompat.getColor(text.getContext(), R.color.accent);
        if (urls.isEmpty()) {
            text.setText(raw);
            text.setMovementMethod(null);
            text.setLinksClickable(false);
            return;
        }
        SpannableString ss = new SpannableString(raw);
        // Prefer Linkify, then reinforce with our extractor for www. / edge cases.
        Linkify.addLinks(ss, Linkify.WEB_URLS);
        for (String u : urls) {
            int from = 0;
            while (from < raw.length()) {
                int idx = raw.indexOf(u, from);
                if (idx < 0) break;
                int end = idx + u.length();
                ClickableSpan[] existing = ss.getSpans(idx, end, ClickableSpan.class);
                for (ClickableSpan e : existing) ss.removeSpan(e);
                final String open = normalizeUrl(u);
                ss.setSpan(new ClickableSpan() {
                    @Override public void onClick(@NonNull View widget) {
                        openUrl(widget, open);
                    }

                    @Override public void updateDrawState(@NonNull TextPaint ds) {
                        ds.setColor(accent);
                        ds.setUnderlineText(true);
                        ds.bgColor = 0;
                    }
                }, idx, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                from = end;
            }
        }
        text.setText(ss);
        text.setMovementMethod(LinkMovementMethod.getInstance());
        text.setHighlightColor(0x333DFF9A);
        text.setLinksClickable(true);
    }

    static List<String> extractUrls(String text) {
        List<String> out = new ArrayList<>();
        if (text == null || text.isEmpty()) return out;
        Matcher m = URL_IN_TEXT.matcher(text);
        while (m.find()) {
            String u = m.group(1);
            if (u == null) continue;
            // Trim trailing punctuation common in chat.
            while (u.length() > 0 && ".,);]!?>\"'".indexOf(u.charAt(u.length() - 1)) >= 0) {
                u = u.substring(0, u.length() - 1);
            }
            if (!u.isEmpty() && !out.contains(u)) out.add(u);
        }
        return out;
    }

    static String normalizeUrl(String url) {
        if (url == null) return "";
        String u = url.trim();
        if (u.toLowerCase(Locale.ROOT).startsWith("www.")) u = "https://" + u;
        return u;
    }

    static boolean isImageUrl(String url) {
        if (url == null) return false;
        String path = Uri.parse(url).getPath();
        if (path == null) path = url;
        return IMAGE_EXT.matcher(path).find()
                || url.toLowerCase(Locale.ROOT).contains("format=jpg")
                || url.toLowerCase(Locale.ROOT).contains("format=png")
                || url.toLowerCase(Locale.ROOT).contains("format=webp");
    }

    static void openUrl(View v, String url) {
        // Hardened: never open system browser (clearnet side-channel). Copy only.
        try {
            String u = normalizeUrl(url);
            android.content.ClipboardManager cm = (android.content.ClipboardManager)
                    v.getContext().getSystemService(android.content.Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(android.content.ClipData.newPlainText("link", u));
                android.widget.Toast.makeText(v.getContext(), "Link copied (browser blocked)",
                        android.widget.Toast.LENGTH_SHORT).show();
            }
        } catch (Exception ignored) {
        }
    }

    private static void loadImage(ImageView image, String url) {
        Bitmap cached = CACHE.get(url);
        if (cached != null && !cached.isRecycled()) {
            image.setImageBitmap(cached);
            return;
        }
        image.setTag(R.id.embedImage, url);
        image.setImageResource(R.drawable.bg_embed_image_placeholder);
        IO.execute(() -> {
            Bitmap bmp = fetchBitmap(url);
            if (bmp == null) return;
            CACHE.put(url, bmp);
            image.post(() -> {
                Object tag = image.getTag(R.id.embedImage);
                if (url.equals(tag)) image.setImageBitmap(bmp);
            });
        });
    }

    private static Bitmap fetchBitmap(String url) {
        try {
            if (SecApp.get().store().isTorEnabled() && !SecApp.get().nostr().pool().isProxyLive()) {
                return null;
            }
            OkHttpClient client = SecApp.get().nostr().pool().mediaClient();
            Request req = new Request.Builder()
                    .url(url)
                    .header("Accept", "image/*,*/*")
                    .header("User-Agent", "")
                    .get()
                    .build();
            try (Response res = client.newCall(req).execute()) {
                if (!res.isSuccessful() || res.body() == null) return null;
                String ct = res.header("Content-Type", "");
                if (ct != null && !ct.isEmpty() && !ct.startsWith("image/")
                        && !ct.startsWith("application/octet-stream")) {
                    return null;
                }
                byte[] bytes = res.body().bytes();
                if (bytes.length == 0 || bytes.length > MAX_BYTES) return null;
                BitmapFactory.Options bounds = new BitmapFactory.Options();
                bounds.inJustDecodeBounds = true;
                BitmapFactory.decodeByteArray(bytes, 0, bytes.length, bounds);
                int w = bounds.outWidth;
                int h = bounds.outHeight;
                if (w <= 0 || h <= 0) return null;
                int sample = 1;
                while (w / sample > 1280 || h / sample > 1280) sample *= 2;
                BitmapFactory.Options opts = new BitmapFactory.Options();
                opts.inSampleSize = sample;
                return BitmapFactory.decodeByteArray(bytes, 0, bytes.length, opts);
            }
        } catch (Exception e) {
            return null;
        }
    }
}
