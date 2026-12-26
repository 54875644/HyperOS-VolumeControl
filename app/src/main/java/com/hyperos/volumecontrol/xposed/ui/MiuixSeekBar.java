package com.hyperos.volumecontrol.xposed.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;

/** HyperOS / Miuix style rounded slider with a soft thumb and no XML resources. */
public final class MiuixSeekBar extends View {
    public interface Listener {
        void onProgressChanged(float progress, boolean fromUser);

        void onProgressFinished(float progress);
    }

    private static final float MAX = 100f;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final Ui.Palette palette;
    private float progress = 100f;
    private Listener listener;

    public MiuixSeekBar(Context context, Ui.Palette palette) {
        super(context);
        this.palette = palette;
        setWillNotDraw(false);
    }

    public void setListener(Listener listener) {
        this.listener = listener;
    }

    public void setProgress(float progress) {
        setProgressInternal(progress, false);
    }

    public float getProgress() {
        return progress;
    }

    private void setProgressInternal(float value, boolean fromUser) {
        float clamped = Math.max(0f, Math.min(MAX, value));
        if (Math.abs(clamped - progress) < 0.001f) return;
        progress = clamped;
        invalidate();
        if (fromUser && listener != null) {
            listener.onProgressChanged(progress, true);
        }
    }

    private float thumbRadius() {
        return Ui.dp(getContext(), 10f);
    }

    private float trackHeight() {
        return Ui.dp(getContext(), 8f);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth();
        float h = getHeight();
        if (w <= 0 || h <= 0) return;
        float r = thumbRadius();
        float trackH = trackHeight();
        float left = r;
        float right = w - r;
        if (right <= left) return;
        float cy = h / 2f;
        boolean enabled = isEnabled();

        rect.set(left, cy - trackH / 2f, right, cy + trackH / 2f);
        paint.setColor(enabled ? palette.track : palette.trackDisabled);
        canvas.drawRoundRect(rect, trackH / 2f, trackH / 2f, paint);

        float ratio = progress / MAX;
        float x = left + (right - left) * ratio;
        if (x > left) {
            rect.set(left, cy - trackH / 2f, x, cy + trackH / 2f);
            paint.setColor(enabled ? palette.accent : Ui.alpha(palette.accent, 0.38f));
            canvas.drawRoundRect(rect, trackH / 2f, trackH / 2f, paint);
        }

        // Soft shadow under the thumb.
        paint.setColor(0x22000000);
        canvas.drawCircle(x, cy + Ui.dp(getContext(), 1.2f), r + Ui.dp(getContext(), 1f), paint);
        paint.setColor(enabled ? 0xFFFFFFFF : (palette.dark ? 0xFF4A4A50 : 0xFFD9D9DE));
        canvas.drawCircle(x, cy, r, paint);

        if (enabled) {
            paint.setColor(Ui.alpha(palette.accent, 0.28f));
            canvas.drawCircle(x, cy, r * 0.30f, paint);
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (!isEnabled()) return false;
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE) {
            float r = thumbRadius();
            float left = r;
            float right = getWidth() - r;
            if (right <= left) return false;
            float ratio = (event.getX() - left) / (right - left);
            ratio = Math.max(0f, Math.min(1f, ratio));
            setProgressInternal(ratio * MAX, true);
            if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
            return true;
        }
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            if (action == MotionEvent.ACTION_UP) performClick();
            if (listener != null) listener.onProgressFinished(progress);
            if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
            return true;
        }
        return super.onTouchEvent(event);
    }

    @Override
    public boolean performClick() {
        super.performClick();
        return true;
    }

    @Override
    public void setEnabled(boolean enabled) {
        super.setEnabled(enabled);
        invalidate();
    }
}