package com.sec.vault.ui;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.View;
import android.view.animation.DecelerateInterpolator;

import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

import com.sec.vault.R;

/**
 * Viewfinder chrome for the scan screen: dimmed surround with a rounded cut-out
 * and accent corner brackets. The cut-out itself stays completely clear. No
 * laser, no sweep, nothing over the camera feed.
 */
public class ScanOverlayView extends View {

    /** Reports the cut-out in view coordinates so the decoder can be framed to match. */
    public interface OnWindowChanged {
        void onWindowChanged(Rect window);
    }

    private static final int CORNER_IDLE = 0x59EDEFEA;

    private final Paint scrimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint framePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint cornerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint flashPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final Path scrimPath = new Path();
    private final Path windowPath = new Path();
    private final Path cornerPath = new Path();
    private final RectF window = new RectF();
    private final RectF arc = new RectF();
    private final Rect windowOut = new Rect();

    private OnWindowChanged listener;
    private ValueAnimator lockAnim;
    private float radius;
    private float lock;
    private boolean scanning = true;
    private int accent;

    public ScanOverlayView(Context context) {
        super(context);
        init();
    }

    public ScanOverlayView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    public ScanOverlayView(Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init();
    }

    private void init() {
        accent = ContextCompat.getColor(getContext(), R.color.accent);
        radius = dp(26);

        scrimPaint.setColor(ContextCompat.getColor(getContext(), R.color.scan_scrim));
        scrimPaint.setStyle(Paint.Style.FILL);

        framePaint.setStyle(Paint.Style.STROKE);
        framePaint.setStrokeWidth(dp(1));
        framePaint.setColor(0x1FEDEFEA);

        cornerPaint.setStyle(Paint.Style.STROKE);
        cornerPaint.setStrokeWidth(dp(3));
        cornerPaint.setStrokeCap(Paint.Cap.ROUND);
        cornerPaint.setStrokeJoin(Paint.Join.ROUND);
        cornerPaint.setColor(accent);

        flashPaint.setStyle(Paint.Style.STROKE);
        flashPaint.setStrokeWidth(dp(2));
        flashPaint.setColor(accent);
    }

    public void setOnWindowChanged(OnWindowChanged l) {
        listener = l;
        if (!window.isEmpty() && listener != null) listener.onWindowChanged(windowOut);
    }

    /** Brackets sit accent while decoding and go quiet when the camera is paused. */
    public void setScanning(boolean on) {
        if (scanning == on) return;
        scanning = on;
        invalidate();
    }

    /** Brackets snap in and the frame glows once a code is locked on. */
    public void flashSuccess() {
        if (lockAnim != null) lockAnim.cancel();
        lockAnim = ValueAnimator.ofFloat(0f, 1f);
        lockAnim.setDuration(520);
        lockAnim.setInterpolator(new DecelerateInterpolator(1.4f));
        lockAnim.addUpdateListener(a -> {
            lock = (float) a.getAnimatedValue();
            invalidate();
        });
        lockAnim.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                lock = 0f;
                invalidate();
            }
        });
        lockAnim.start();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        layoutWindow(w, h);
    }

    private void layoutWindow(int w, int h) {
        if (w <= 0 || h <= 0) return;
        float side = Math.min(Math.min(w, h) * 0.78f, Math.min(w, h) - dp(36));
        side = Math.max(side, dp(140));
        radius = Math.min(dp(28), side * 0.16f);

        // Centred, matching how the decoder frames its crop.
        float cx = w / 2f;
        float cy = h / 2f;
        window.set(cx - side / 2f, cy - side / 2f, cx + side / 2f, cy + side / 2f);
        window.round(windowOut);

        windowPath.reset();
        windowPath.addRoundRect(window, radius, radius, Path.Direction.CW);

        scrimPath.reset();
        scrimPath.setFillType(Path.FillType.EVEN_ODD);
        scrimPath.addRect(0, 0, w, h, Path.Direction.CW);
        scrimPath.addRoundRect(window, radius, radius, Path.Direction.CW);

        buildCorners();

        if (listener != null) listener.onWindowChanged(windowOut);
    }

    private void buildCorners() {
        float r = radius;
        float arm = Math.max(dp(16), Math.min(dp(38), window.width() * 0.15f));
        cornerPath.reset();

        cornerPath.moveTo(window.left, window.top + r + arm);
        cornerPath.lineTo(window.left, window.top + r);
        arc.set(window.left, window.top, window.left + 2 * r, window.top + 2 * r);
        cornerPath.arcTo(arc, 180, 90, false);
        cornerPath.lineTo(window.left + r + arm, window.top);

        cornerPath.moveTo(window.right - r - arm, window.top);
        cornerPath.lineTo(window.right - r, window.top);
        arc.set(window.right - 2 * r, window.top, window.right, window.top + 2 * r);
        cornerPath.arcTo(arc, 270, 90, false);
        cornerPath.lineTo(window.right, window.top + r + arm);

        cornerPath.moveTo(window.right, window.bottom - r - arm);
        cornerPath.lineTo(window.right, window.bottom - r);
        arc.set(window.right - 2 * r, window.bottom - 2 * r, window.right, window.bottom);
        cornerPath.arcTo(arc, 0, 90, false);
        cornerPath.lineTo(window.right - r - arm, window.bottom);

        cornerPath.moveTo(window.left + r + arm, window.bottom);
        cornerPath.lineTo(window.left + r, window.bottom);
        arc.set(window.left, window.bottom - 2 * r, window.left + 2 * r, window.bottom);
        cornerPath.arcTo(arc, 90, 90, false);
        cornerPath.lineTo(window.left, window.bottom - r - arm);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (window.isEmpty()) return;

        canvas.drawPath(scrimPath, scrimPaint);
        canvas.drawPath(windowPath, framePaint);

        canvas.save();
        if (lock > 0f) {
            float s = 1f - 0.055f * (float) Math.sin(Math.PI * lock);
            canvas.scale(s, s, window.centerX(), window.centerY());
        }
        cornerPaint.setColor(scanning || lock > 0f ? accent : CORNER_IDLE);
        canvas.drawPath(cornerPath, cornerPaint);
        canvas.restore();

        if (lock > 0f) {
            flashPaint.setAlpha((int) (200 * (1f - lock)));
            canvas.drawPath(windowPath, flashPaint);
        }
    }

    private float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }

    @Override
    protected void onDetachedFromWindow() {
        if (lockAnim != null) lockAnim.cancel();
        super.onDetachedFromWindow();
    }
}
