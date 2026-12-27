package com.hyperos.volumecontrol.xposed.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewParent;

/**
 * Vertical slider matching Miuix's capsule track, bottom-up fill, and circular thumb.
 * Miuix's Android components use 28dp-wide vertical sliders with a 72% thumb.
 */
public final class MiuixVerticalSlider extends View {
    public interface Listener {
        void onProgressChanged(float progress, boolean fromUser);

        void onProgressFinished(float progress);
    }

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path clip = new Path();
    private final RectF bounds = new RectF();
    private final Ui.Palette palette;
    private float progress;
    private boolean enabled = true;
    private boolean dragging;
    private Listener listener;

    public MiuixVerticalSlider(Context context, Ui.Palette palette) {
        super(context);
        this.palette = palette;
        setClickable(true);
        setFocusable(true);
    }

    public void setListener(Listener listener) {
        this.listener = listener;
    }

    public float getProgress() {
        return progress;
    }

    public void setProgress(float progress) {
        float next = clamp(progress);
        if (Math.abs(next - this.progress) < 0.0005f) return;
        this.progress = next;
        invalidate();
    }

    @Override
    public void setEnabled(boolean enabled) {
        if (this.enabled != enabled) {
            this.enabled = enabled;
            invalidate();
        }
        super.setEnabled(enabled);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;
        float radius = w / 2f;
        float thumbRadius = w * 0.36f;
        float available = Math.max(0f, h - 2f * radius);
        float centerY = radius + (1f - Math.max(0f, Math.min(1f, progress))) * available;

        clip.rewind();
        bounds.set(0f, 0f, w, h);
        clip.addRoundRect(bounds, radius, radius, Path.Direction.CW);

        canvas.save();
        canvas.clipPath(clip);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(enabled ? palette.track : palette.trackDisabled);
        canvas.drawRect(0f, 0f, w, h, paint);
        paint.setColor(enabled ? palette.accent : Ui.alpha(palette.accent, 0.30f));
        canvas.drawRect(0f, centerY, w, h, paint);
        canvas.restore();

        paint.setColor(enabled ? 0xFFFFFFFF : 0x66FFFFFF);
        canvas.drawCircle(w / 2f, centerY, thumbRadius, paint);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (!enabled) return false;
        int action = event.getActionMasked();
        switch (action) {
            case MotionEvent.ACTION_DOWN:
                dragging = true;
                ViewParent parent = getParent();
                if (parent != null) parent.requestDisallowInterceptTouchEvent(true);
                updateFromTouch(event.getY());
                return true;
            case MotionEvent.ACTION_MOVE:
                if (dragging) updateFromTouch(event.getY());
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (dragging) {
                    updateFromTouch(event.getY());
                    dragging = false;
                    if (listener != null) listener.onProgressFinished(progress);
                }
                return true;
            default:
                return super.onTouchEvent(event);
        }
    }

    private void updateFromTouch(float y) {
        int h = getHeight();
        int w = getWidth();
        float radius = w / 2f;
        float available = Math.max(1f, h - 2f * radius);
        float next = clamp(1f - (y - radius) / available);
        if (Math.abs(next - progress) < 0.0005f) return;
        progress = next;
        if (listener != null) listener.onProgressChanged(progress, true);
        invalidate();
    }

    private static float clamp(float value) {
        return Math.max(0f, Math.min(1f, value));
    }
}
