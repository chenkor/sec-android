package com.sec.vault.net;

import android.content.Context;
import android.media.MediaMetadataRetriever;
import android.media.MediaPlayer;
import android.media.MediaRecorder;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import com.sec.vault.nostr.MsgCodec;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;

/** Record / play short AAC voice notes. */
public final class VoiceIo {
    public interface ProgressListener {
        void onProgress(int positionMs, int durationMs);

        void onComplete();
    }

    private MediaRecorder recorder;
    private File tmpFile;
    private MediaPlayer player;
    private String playingPath;
    private ProgressListener progressListener;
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

    public File startRecording(Context context) throws IOException {
        stopRecordingDiscard();
        File dir = new File(context.getFilesDir(), "voice");
        if (!dir.exists() && !dir.mkdirs()) throw new IOException("voice dir");
        tmpFile = new File(dir, "rec-" + System.currentTimeMillis() + ".m4a");
        MediaRecorder r = Build.VERSION.SDK_INT >= 31
                ? new MediaRecorder(context)
                : new MediaRecorder();
        r.setAudioSource(MediaRecorder.AudioSource.MIC);
        r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
        r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);
        r.setAudioSamplingRate(16000);
        r.setAudioEncodingBitRate(24000);
        r.setAudioChannels(1);
        r.setMaxDuration(MsgCodec.MAX_VOICE_MS);
        r.setOutputFile(tmpFile.getAbsolutePath());
        r.prepare();
        r.start();
        recorder = r;
        return tmpFile;
    }

    /** 0–100 amplitude while recording; 0 if idle. */
    public int amplitudePercent() {
        if (recorder == null) return 0;
        try {
            int amp = recorder.getMaxAmplitude();
            // MediaRecorder max is ~32767; map to a lively 8–100 curve.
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

    public static File saveVoice(Context context, String id, byte[] data) throws IOException {
        File dir = new File(context.getFilesDir(), "voice");
        if (!dir.exists() && !dir.mkdirs()) throw new IOException("voice dir");
        File out = new File(dir, id + ".m4a");
        try (FileOutputStream fos = new FileOutputStream(out)) {
            fos.write(data);
        }
        return out;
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

    public void play(File file, ProgressListener listener) throws IOException {
        if (file == null || !file.exists()) throw new IOException("audio missing");
        if (playingPath != null && playingPath.equals(file.getAbsolutePath()) && player != null) {
            if (player.isPlaying()) {
                player.pause();
                main.removeCallbacks(tick);
                if (listener != null) {
                    listener.onProgress(player.getCurrentPosition(), Math.max(player.getDuration(), 0));
                }
                return;
            }
            player.start();
            progressListener = listener;
            main.removeCallbacks(tick);
            main.post(tick);
            return;
        }
        stopPlayback();
        MediaPlayer mp = new MediaPlayer();
        mp.setDataSource(file.getAbsolutePath());
        mp.setOnCompletionListener(p -> {
            int dur = 0;
            try {
                dur = Math.max(p.getDuration(), 0);
            } catch (Exception ignored) {
            }
            stopPlayback();
            if (listener != null) {
                listener.onProgress(dur, dur);
                listener.onComplete();
            }
        });
        mp.setOnErrorListener((p, what, extra) -> {
            stopPlayback();
            if (listener != null) listener.onComplete();
            return true;
        });
        mp.prepare();
        mp.start();
        player = mp;
        playingPath = file.getAbsolutePath();
        progressListener = listener;
        main.removeCallbacks(tick);
        main.post(tick);
    }

    public void stopPlayback() {
        main.removeCallbacks(tick);
        progressListener = null;
        playingPath = null;
        if (player != null) {
            try {
                player.stop();
            } catch (Exception ignored) {
            }
            try {
                player.release();
            } catch (Exception ignored) {
            }
            player = null;
        }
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
