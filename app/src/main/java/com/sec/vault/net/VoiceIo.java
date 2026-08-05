package com.sec.vault.net;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaMetadataRetriever;
import android.media.MediaPlayer;
import android.media.MediaRecorder;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import com.sec.vault.crypto.AesGcm;
import com.sec.vault.nostr.MsgCodec;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * Record / play short voice notes.
 * API 29+: Opus in OGG (playable in Electron/Chromium).
 * Older APIs: AAC in MPEG-4 (.m4a). Phones can play these; stock Electron cannot.
 */
public final class VoiceIo {
    public interface ProgressListener {
        void onProgress(int positionMs, int durationMs);

        void onComplete();

        default void onError(String message) {
            onComplete();
        }
    }

    private MediaRecorder recorder;
    private File tmpFile;
    private MediaPlayer player;
    private FileInputStream playerStream;
    private String playingPath;
    private boolean prepared;
    private ProgressListener progressListener;
    private AudioManager audioManager;
    private AudioFocusRequest focusRequest;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (player == null || progressListener == null) return;
            try {
                int pos = player.getCurrentPosition();
                int dur = Math.max(player.getDuration(), 0);
                progressListener.onProgress(pos, dur);
                if (player.isPlaying()) {
                    main.postDelayed(this, 40);
                }
            } catch (Exception ignored) {
            }
        }
    };

    private static final String SEALED_EXT = ".secv";

    public static File voiceDir(Context context) {
        return new File(context.getFilesDir(), "voice");
    }

    /** Decrypted play cache. Wiped on vault lock. */
    public static File openDir(Context context) {
        return new File(context.getCacheDir(), "voice-open");
    }

    /** Prefer sealed blob; legacy plaintext only while migrating. */
    public static File fileForId(Context context, String id) {
        File dir = voiceDir(context);
        File sealed = new File(dir, id + SEALED_EXT);
        if (sealed.exists()) return sealed;
        File ogg = new File(dir, id + ".ogg");
        if (ogg.exists()) return ogg;
        return new File(dir, id + ".m4a");
    }

    /** OggS… →.ogg; otherwise assume MPEG-4/AAC →.m4a. */
    public static String extForAudio(byte[] data) {
        if (data != null && data.length >= 4
                && data[0] == 'O' && data[1] == 'g' && data[2] == 'g' && data[3] == 'S') {
            return ".ogg";
        }
        return ".m4a";
    }

    /**
     * Resolve a playable plaintext file. Sealed blobs need {@code sessionKey}.
     * Returns a cache file under {@link #openDir} for sealed audio. Wiped on lock.
     */
    public static File resolve(Context context, String id, String audioPath, byte[] sessionKey) {
        if (context == null || id == null) return null;
        try {
            File sealed = new File(voiceDir(context), id + SEALED_EXT);
            if (sealed.exists() && sealed.length() > 32) {
                if (sessionKey == null) return null;
                return openSealed(context, id, sealed, sessionKey);
            }
            if (audioPath != null && !audioPath.isEmpty()) {
                File f = new File(audioPath);
                if (f.getName().endsWith(SEALED_EXT) && f.exists() && sessionKey != null) {
                    return openSealed(context, id, f, sessionKey);
                }
                if (f.exists() && f.length() > 32 && !f.getName().endsWith(SEALED_EXT)) return f;
            }
            File dir = voiceDir(context);
            File ogg = new File(dir, id + ".ogg");
            if (ogg.exists() && ogg.length() > 32) return ogg;
            File m4a = new File(dir, id + ".m4a");
            if (m4a.exists() && m4a.length() > 32) return m4a;
        } catch (Exception ignored) {
        }
        return null;
    }

    /** @deprecated use {@link #resolve(Context, String, String, byte[])} */
    public static File resolve(Context context, String id, String audioPath) {
        return resolve(context, id, audioPath, null);
    }

    public File startRecording(Context context) throws IOException {
        stopRecordingDiscard();
        File dir = voiceDir(context);
        if (!dir.exists() && !dir.mkdirs()) throw new IOException("voice dir");
        // Opus/OGG is Chromium-safe (desktop Electron). AAC needs proprietary codecs.
        boolean opus = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q;
        tmpFile = new File(dir, "rec-" + System.currentTimeMillis() + (opus ? ".ogg" : ".m4a"));
        MediaRecorder r = Build.VERSION.SDK_INT >= 31
                ? new MediaRecorder(context)
                : new MediaRecorder();
        r.setAudioSource(MediaRecorder.AudioSource.MIC);
        if (opus) {
            r.setOutputFormat(MediaRecorder.OutputFormat.OGG);
            r.setAudioEncoder(MediaRecorder.AudioEncoder.OPUS);
            r.setAudioEncodingBitRate(20000);
        } else {
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);
            r.setAudioEncodingBitRate(24000);
        }
        r.setAudioSamplingRate(16000);
        r.setAudioChannels(1);
        r.setMaxDuration(MsgCodec.MAX_VOICE_MS);
        r.setOutputFile(tmpFile.getAbsolutePath());
        r.prepare();
        r.start();
        recorder = r;
        return tmpFile;
    }

    /** 0. 100 amplitude while recording; 0 if idle. */
    public int amplitudePercent() {
        if (recorder == null) return 0;
        try {
            int amp = recorder.getMaxAmplitude();
            float n = Math.min(1f, amp / 12000f);
            return Math.max(8, Math.round(n * n * 100f));
        } catch (Exception e) {
            return 12;
        }
    }

    public byte[] stopRecordingBytes() throws IOException {
        if (recorder == null) return null;
        try {
            recorder.stop();
        } catch (Exception ignored) {
        }
        try {
            recorder.release();
        } catch (Exception ignored) {
        }
        recorder = null;
        if (tmpFile == null || !tmpFile.exists()) return null;
        byte[] data = readFile(tmpFile);
        //noinspection ResultOfMethodCallIgnored
        tmpFile.delete();
        tmpFile = null;
        return data;
    }

    public void stopRecordingDiscard() {
        if (recorder != null) {
            try {
                recorder.stop();
            } catch (Exception ignored) {
            }
            try {
                recorder.release();
            } catch (Exception ignored) {
            }
            recorder = null;
        }
        if (tmpFile != null && tmpFile.exists()) {
            //noinspection ResultOfMethodCallIgnored
            tmpFile.delete();
        }
        tmpFile = null;
    }

    public boolean isRecording() {
        return recorder != null;
    }

    /** Seal voice bytes with the vault DEK. Plaintext never stays on disk. */
    public static File saveVoice(Context context, String id, byte[] data, byte[] sessionKey)
            throws IOException {
        if (sessionKey == null) throw new IOException("vault locked");
        if (data == null || data.length == 0) throw new IOException("empty audio");
        File dir = voiceDir(context);
        if (!dir.exists() && !dir.mkdirs()) throw new IOException("voice dir");
        try {
            String sealed = AesGcm.encryptBytes(sessionKey, data);
            File out = new File(dir, id + SEALED_EXT);
            try (FileOutputStream fos = new FileOutputStream(out)) {
                fos.write(sealed.getBytes(StandardCharsets.US_ASCII));
            }
            // Remove any legacy plaintext siblings.
            //noinspection ResultOfMethodCallIgnored
            new File(dir, id + ".ogg").delete();
            //noinspection ResultOfMethodCallIgnored
            new File(dir, id + ".m4a").delete();
            return out;
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException(e.getMessage() == null ? "seal voice" : e.getMessage(), e);
        }
    }

    /** @deprecated plaintext save. Use sealed overload */
    public static File saveVoice(Context context, String id, byte[] data) throws IOException {
        throw new IOException("voice must be sealed with session key");
    }

    private static File openSealed(Context context, String id, File sealed, byte[] key)
            throws Exception {
        File dir = openDir(context);
        if (!dir.exists() && !dir.mkdirs()) throw new IOException("open cache");
        byte[] payload = readFile(sealed);
        String b64 = new String(payload, StandardCharsets.US_ASCII).trim();
        byte[] plain = AesGcm.decryptBytes(key, b64);
        String ext = extForAudio(plain);
        File out = new File(dir, id + ext);
        try (FileOutputStream fos = new FileOutputStream(out)) {
            fos.write(plain);
        }
        AesGcm.wipe(plain);
        return out;
    }

    /** Wipe decrypted play cache + leftover plaintext recordings. Call on vault lock. */
    public static void wipeOpenCache(Context context) {
        if (context == null) return;
        deleteTree(openDir(context));
        File dir = voiceDir(context);
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File f : files) {
            String n = f.getName();
            if (n.endsWith(".ogg") || n.endsWith(".m4a") || n.startsWith("rec-")) {
                //noinspection ResultOfMethodCallIgnored
                f.delete();
            }
        }
    }

    /** On unlock: migrate any leftover plaintext voice files into sealed blobs. */
    public static void sealLegacyPlaintext(Context context, byte[] sessionKey) {
        if (context == null || sessionKey == null) return;
        File dir = voiceDir(context);
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File f : files) {
            String n = f.getName();
            if (!n.endsWith(".ogg") && !n.endsWith(".m4a")) continue;
            if (n.startsWith("rec-")) {
                //noinspection ResultOfMethodCallIgnored
                f.delete();
                continue;
            }
            String id = n.substring(0, n.lastIndexOf('.'));
            try {
                byte[] data = readFile(f);
                saveVoice(context, id, data, sessionKey);
                AesGcm.wipe(data);
            } catch (Exception ignored) {
            }
        }
    }

    private static void deleteTree(File dir) {
        if (dir == null || !dir.exists()) return;
        File[] files = dir.listFiles();
        if (files != null) {
            for (File f : files) {
                //noinspection ResultOfMethodCallIgnored
                f.delete();
            }
        }
        //noinspection ResultOfMethodCallIgnored
        dir.delete();
    }

    public static int durationMs(File file) {
        if (file == null || !file.exists()) return 0;
        MediaMetadataRetriever mmr = new MediaMetadataRetriever();
        try {
            mmr.setDataSource(file.getAbsolutePath());
            String d = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
            return d == null ? 0 : Integer.parseInt(d);
        } catch (Exception e) {
            return 0;
        } finally {
            try {
                mmr.release();
            } catch (Exception ignored) {
            }
        }
    }

    public void play(Context context, File file, ProgressListener listener) throws IOException {
        if (file == null || !file.exists() || file.length() < 32) {
            throw new IOException("audio missing");
        }
        final String path = file.getAbsolutePath();
        if (playingPath != null && playingPath.equals(path) && player != null && prepared) {
            progressListener = listener;
            if (player.isPlaying()) {
                player.pause();
                main.removeCallbacks(tick);
                if (listener != null) {
                    // Progress with player paused. UI flips icon via isPlaying().
                    listener.onProgress(player.getCurrentPosition(), Math.max(player.getDuration(), 0));
                }
                return;
            }
            requestAudioFocus(context);
            player.start();
            main.removeCallbacks(tick);
            main.post(tick);
            if (listener != null) {
                listener.onProgress(player.getCurrentPosition(), Math.max(player.getDuration(), 0));
            }
            return;
        }
        stopPlayback();
        requestAudioFocus(context);

        final ProgressListener cb = listener;
        final MediaPlayer mp = new MediaPlayer();
        try {
            mp.setAudioAttributes(new AudioAttributes.Builder()
                   .setUsage(AudioAttributes.USAGE_MEDIA)
                   .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                   .build());
            mp.setVolume(1f, 1f);
            mp.setDataSource(path);
            mp.setOnCompletionListener(p -> {
                int dur = 0;
                try {
                    dur = Math.max(p.getDuration(), 0);
                } catch (Exception ignored) {
                }
                stopPlayback();
                if (cb != null) {
                    cb.onProgress(dur, dur);
                    cb.onComplete();
                }
            });
            mp.setOnErrorListener((p, what, extra) -> {
                stopPlayback();
                if (cb != null) cb.onError("Play error " + what + "/" + extra);
                return true;
            });
            mp.setOnPreparedListener(p -> {
                if (player != p) return; // superseded
                try {
                    prepared = true;
                    p.start();
                    progressListener = cb;
                    main.removeCallbacks(tick);
                    main.post(tick);
                    if (cb != null) {
                        cb.onProgress(0, Math.max(p.getDuration(), 0));
                    }
                } catch (Exception e) {
                    stopPlayback();
                    if (cb != null) {
                        cb.onError(e.getMessage() == null ? "start failed" : e.getMessage());
                    }
                }
            });
            player = mp;
            playingPath = path;
            prepared = false;
            progressListener = cb;
            mp.prepareAsync();
        } catch (IOException e) {
            try {
                mp.release();
            } catch (Exception ignored) {
            }
            player = null;
            playingPath = null;
            prepared = false;
            abandonAudioFocus();
            throw e;
        }
    }

    private void closePlayerStream() {
        if (playerStream != null) {
            try {
                playerStream.close();
            } catch (Exception ignored) {
            }
            playerStream = null;
        }
    }

    private void requestAudioFocus(Context context) {
        if (context == null) return;
        audioManager = (AudioManager) context.getApplicationContext()
               .getSystemService(Context.AUDIO_SERVICE);
        if (audioManager == null) return;
        try {
            audioManager.setMode(AudioManager.MODE_NORMAL);
        } catch (Exception ignored) {
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            if (focusRequest == null) {
                focusRequest = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                       .setAudioAttributes(new AudioAttributes.Builder()
                               .setUsage(AudioAttributes.USAGE_MEDIA)
                               .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                               .build())
                       .setAcceptsDelayedFocusGain(true)
                       .setOnAudioFocusChangeListener(focusChange -> {
                            if (focusChange == AudioManager.AUDIOFOCUS_LOSS
                                    || focusChange == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                                if (player != null && player.isPlaying()) {
                                    try {
                                        player.pause();
                                    } catch (Exception ignored) {
                                    }
                                    main.removeCallbacks(tick);
                                }
                            } else if (focusChange == AudioManager.AUDIOFOCUS_GAIN) {
                                if (player != null && !player.isPlaying()) {
                                    try {
                                        player.start();
                                        main.removeCallbacks(tick);
                                        main.post(tick);
                                    } catch (Exception ignored) {
                                    }
                                }
                            }
                        })
                       .build();
            }
            audioManager.requestAudioFocus(focusRequest);
        } else {
            audioManager.requestAudioFocus(null, AudioManager.STREAM_MUSIC,
                    AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK);
        }
    }

    private void abandonAudioFocus() {
        if (audioManager == null) return;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && focusRequest != null) {
                audioManager.abandonAudioFocusRequest(focusRequest);
            } else {
                audioManager.abandonAudioFocus(null);
            }
        } catch (Exception ignored) {
        }
    }

    public void stopPlayback() {
        main.removeCallbacks(tick);
        progressListener = null;
        playingPath = null;
        prepared = false;
        if (player != null) {
            try {
                player.setOnCompletionListener(null);
                player.setOnErrorListener(null);
                player.setOnPreparedListener(null);
            } catch (Exception ignored) {
            }
            try {
                if (player.isPlaying()) player.stop();
            } catch (Exception ignored) {
            }
            try {
                player.release();
            } catch (Exception ignored) {
            }
            player = null;
        }
        closePlayerStream();
        abandonAudioFocus();
    }

    public boolean isPlaying() {
        return player != null && player.isPlaying();
    }

    public boolean isPlayingPath(String path) {
        return path != null && path.equals(playingPath) && player != null && player.isPlaying();
    }

    public boolean isActivePath(String path) {
        return path != null && path.equals(playingPath) && player != null;
    }

    public String playingPath() {
        return playingPath;
    }

    private static byte[] readFile(File f) throws IOException {
        try (FileInputStream in = new FileInputStream(f);
             ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            return bos.toByteArray();
        }
    }
}
