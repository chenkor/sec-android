package com.sec.vault.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.util.AttributeSet;
import android.view.View;

import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

import com.sec.vault.R;

/** Sharp HUD bars for live voice capture. */
public class WaveformView extends View {
    private static final int BARS = 32;
    private final float[] levels = new float[BARS];
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private float target = 0.16f;
    private boolean active;

    public WaveformView(Context context) {
        super(context);
        init();
    }

    public WaveformView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    public WaveformView(Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init();
    }

    private void init() {
        paint.setColor(ContextCompat.getColor(getContext(), R.color.accent));
        paint.setStrokeCap(Paint.Cap.BUTT);
        for (int i = 0; i < BARS; i++) levels[i] = 0.1f;
    }

    public void setWaveColor(int color) {
        paint.setColor(color);
        invalidate();
    }

    /** amplitude 0. 100 */
    public void pushAmplitude(int amplitudePercent) {
        active = true;
        target = Math.max(0.1f, Math.min(1f, amplitudePercent / 100f));
        System.arraycopy(levels, 1, levels, 0, BARS - 1);
        float jitter = 0.7f + (float) (Math.random() * 0.3f);
        levels[BARS - 1] = levels[BARS - 2] * 0.4f + target * jitter * 0.6f;
        invalidate();
    }

    public void reset() {
        active = false;
        target = 0.16f;
        for (int i = 0; i < BARS; i++) levels[i] = 0.1f;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        float stroke = Math.max(2f, w / (BARS * 2.4f));
        paint.setStrokeWidth(stroke);
        float step = (w - stroke) / (BARS - 1f);
        float x = stroke * 0.5f;
        float mid = h * 0.5f;
        float max = h * 0.46f;

        if (!active) {
            long t = System.currentTimeMillis();
            for (int i = 0; i < BARS; i++) {
                float pulse = 0.12f + 0.08f * (float) Math.sin((t / 320.0) + i * 0.55);
                float half = max * pulse;
                canvas.drawLine(x, mid - half, x, mid + half, paint);
                x += step;
            }
            postInvalidateOnAnimation();
            return;
        }

        for (int i = 0; i < BARS; i++) {
            float half = max * Math.max(0.08f, levels[i]);
            canvas.drawLine(x, mid - half, x, mid + half, paint);
            x += step;
        }
    }
}
