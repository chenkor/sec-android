package com.sec.vault.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.util.AttributeSet;
import android.view.View;

import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

import com.sec.vault.R;

/** Deterministic waveform bars for voice bubbles, with playback scrub fill. */
public class VoiceBarsView extends View {
    private static final int BARS = 28;
    private final float[] levels = new float[BARS];
    private final Paint played = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rest = new Paint(Paint.ANTI_ALIAS_FLAG);
    private float progress; // 0. 1
    private boolean playing;

    public VoiceBarsView(Context context) {
        super(context);
        init();
    }

    public VoiceBarsView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    public VoiceBarsView(Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init();
    }

    private void init() {
        played.setColor(ContextCompat.getColor(getContext(), R.color.accent));
        rest.setColor(ContextCompat.getColor(getContext(), R.color.line));
        played.setStrokeCap(Paint.Cap.ROUND);
        rest.setStrokeCap(Paint.Cap.ROUND);
        setSeed("default");
    }

    public void setColors(int playedColor, int restColor) {
        played.setColor(playedColor);
        rest.setColor(restColor);
        invalidate();
    }

    /** Stable pseudo-waveform from message id. */
    public void setSeed(String seed) {
        int h = seed == null ? 0 : seed.hashCode();
        for (int i = 0; i < BARS; i++) {
            h = h * 1103515245 + 12345;
            float n = ((h >>> 16) & 0x7fff) / 32767f;
            // Soft envelope. Taller in the middle, never flat.
            float env = 0.35f + 0.65f * (float) Math.sin(Math.PI * i / (BARS - 1));
            levels[i] = 0.18f + env * (0.35f + 0.65f * n);
        }
        invalidate();
    }

    public void setProgress(float p) {
        progress = Math.max(0f, Math.min(1f, p));
        invalidate();
    }

    public void setPlaying(boolean on) {
        if (playing == on) return;
        playing = on;
        if (on) postInvalidateOnAnimation();
        else invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        float stroke = Math.max(2.5f, w / (BARS * 2.8f));
        played.setStrokeWidth(stroke);
        rest.setStrokeWidth(stroke);
        float gap = (w - stroke) / (BARS - 1f);
        float mid = h * 0.5f;
        float max = h * 0.42f;
        float playHead = progress * BARS;

        long t = playing ? System.currentTimeMillis() : 0L;
        for (int i = 0; i < BARS; i++) {
            float x = stroke * 0.5f + i * gap;
            float level = levels[i];
            if (playing && i == Math.min(BARS - 1, (int) playHead)) {
                level = Math.min(1f, level + 0.15f * (0.5f + 0.5f * (float) Math.sin(t / 90.0)));
            }
            float half = max * level;
            Paint p = (i + 1) <= playHead ? played : rest;
            canvas.drawLine(x, mid - half, x, mid + half, p);
        }
        if (playing) postInvalidateOnAnimation();
    }
}
