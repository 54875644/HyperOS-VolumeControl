package com.hyperos.volumecontrol.xposed.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.View;

/** Self-contained line glyphs so the panel does not depend on extra drawable resources. */
public final class GlyphView extends View {
    public static final int MEDIA = 0;
    public static final int CALL = 1;
    public static final int RING = 2;
    public static final int ALARM = 3;
    public static final int LOCK = 4;
    public static final int UNLOCK = 5;
    public static final int CLOSE = 6;
    public static final int CHEVRON_LEFT = 7;
    public static final int CHEVRON_RIGHT = 8;

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private int type;
    private int color = 0xFF111114;

    public GlyphView(Context context, int type, int color) {
        super(context);
        this.type = type;
        this.color = color;
        fill.setStyle(Paint.Style.FILL);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeCap(Paint.Cap.ROUND);
        stroke.setStrokeJoin(Paint.Join.ROUND);
        updatePaint();
    }

    public void setType(int type) {
        this.type = type;
        invalidate();
    }

    public void setColor(int color) {
        this.color = color;
        updatePaint();
        invalidate();
    }

    private void updatePaint() {
        fill.setColor(color);
        stroke.setColor(color);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth();
        float h = getHeight();
        float size = Math.min(w, h);
        float inset = size * 0.05f;
        float scale = (size - inset * 2f) / 24f;
        canvas.save();
        canvas.translate((w - size) / 2f + inset, (h - size) / 2f + inset);
        canvas.scale(scale, scale);
        stroke.setStrokeWidth(size > 0 ? Math.max(1.4f, 2.0f / scale) : 2f);
        switch (type) {
            case MEDIA:
                drawMedia(canvas);
                break;
            case CALL:
                drawCall(canvas);
                break;
            case RING:
                drawRing(canvas);
                break;
            case ALARM:
                drawAlarm(canvas);
                break;
            case LOCK:
            case UNLOCK:
                drawLock(canvas, type == UNLOCK);
                break;
            case CLOSE:
                canvas.drawLine(7f, 7f, 17f, 17f, stroke);
                canvas.drawLine(17f, 7f, 7f, 17f, stroke);
                break;
            case CHEVRON_LEFT:
                path.reset();
                path.moveTo(14.5f, 6.5f);
                path.lineTo(9f, 12f);
                path.lineTo(14.5f, 17.5f);
                canvas.drawPath(path, stroke);
                break;
            case CHEVRON_RIGHT:
                path.reset();
                path.moveTo(9.5f, 6.5f);
                path.lineTo(15f, 12f);
                path.lineTo(9.5f, 17.5f);
                canvas.drawPath(path, stroke);
                break;
            default:
                drawMedia(canvas);
                break;
        }
        canvas.restore();
    }

    private void drawMedia(Canvas canvas) {
        path.reset();
        path.moveTo(3.5f, 9.3f);
        path.lineTo(7.6f, 9.3f);
        path.lineTo(12.6f, 5.2f);
        path.lineTo(12.6f, 18.8f);
        path.lineTo(7.6f, 14.7f);
        path.lineTo(3.5f, 14.7f);
        path.close();
        canvas.drawPath(path, fill);
        path.reset();
        path.moveTo(15.4f, 9.2f);
        path.quadTo(17.6f, 12f, 15.4f, 14.8f);
        canvas.drawPath(path, stroke);
        path.reset();
        path.moveTo(18.2f, 6.8f);
        path.quadTo(22.2f, 12f, 18.2f, 17.2f);
        canvas.drawPath(path, stroke);
    }

    private void drawCall(Canvas canvas) {
        path.reset();
        path.moveTo(6.2f, 3.2f);
        path.cubicTo(4.9f, 3.3f, 3.8f, 4.5f, 3.9f, 5.9f);
        path.cubicTo(4.5f, 13.4f, 10.6f, 19.5f, 18.1f, 20.1f);
        path.cubicTo(19.5f, 20.2f, 20.7f, 19.1f, 20.8f, 17.8f);
        path.lineTo(20.8f, 15.4f);
        path.lineTo(16.5f, 14.6f);
        path.lineTo(15.0f, 16.1f);
        path.cubicTo(12.7f, 14.9f, 9.2f, 11.3f, 7.9f, 9.0f);
        path.lineTo(9.4f, 7.5f);
        path.lineTo(8.6f, 3.2f);
        path.close();
        canvas.drawPath(path, fill);
    }

    private void drawRing(Canvas canvas) {
        path.reset();
        path.moveTo(12f, 4.2f);
        path.cubicTo(8.7f, 4.2f, 6.3f, 6.8f, 6.3f, 10.1f);
        path.lineTo(6.3f, 14.2f);
        path.lineTo(4.4f, 16.6f);
        path.lineTo(19.6f, 16.6f);
        path.lineTo(17.7f, 14.2f);
        path.lineTo(17.7f, 10.1f);
        path.cubicTo(17.7f, 6.8f, 15.3f, 4.2f, 12f, 4.2f);
        path.close();
        canvas.drawPath(path, stroke);
        path.reset();
        path.moveTo(10f, 19.2f);
        path.quadTo(12f, 20.8f, 14f, 19.2f);
        canvas.drawPath(path, stroke);
    }

    private void drawAlarm(Canvas canvas) {
        RectF r = new RectF(5.2f, 6.2f, 18.8f, 19.8f);
        canvas.drawOval(r, stroke);
        path.reset();
        path.moveTo(12f, 9.2f);
        path.lineTo(12f, 13.2f);
        path.lineTo(15.0f, 15.0f);
        canvas.drawPath(path, stroke);
        canvas.drawLine(4.0f, 5.4f, 6.2f, 3.4f, stroke);
        canvas.drawLine(20.0f, 5.4f, 17.8f, 3.4f, stroke);
        canvas.drawLine(7.6f, 19.4f, 5.8f, 21.2f, stroke);
        canvas.drawLine(16.4f, 19.4f, 18.2f, 21.2f, stroke);
    }

    private void drawLock(Canvas canvas, boolean unlocked) {
        RectF body = new RectF(6.3f, 11.2f, 17.7f, 19.6f);
        canvas.drawRoundRect(body, 2.2f, 2.2f, stroke);
        path.reset();
        path.moveTo(9.0f, 11.2f);
        path.lineTo(9.0f, 8.6f);
        path.cubicTo(9.0f, 6.7f, 10.3f, 5.4f, 12.0f, 5.4f);
        if (unlocked) {
            path.cubicTo(13.7f, 5.4f, 15.0f, 6.7f, 15.0f, 8.8f);
        } else {
            path.cubicTo(13.7f, 5.4f, 15.0f, 6.7f, 15.0f, 8.6f);
            path.lineTo(15.0f, 11.2f);
        }
        canvas.drawPath(path, stroke);
        canvas.drawCircle(12f, 15.0f, 1.25f, fill);
    }
}