package com.hyperos.volumecontrol.xposed.ui;

import android.content.Context;
import android.graphics.drawable.Drawable;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.FrameLayout;

/** Miuix-style circular icon button for the media-volume lock. */
public final class LockToggleView extends FrameLayout {
    private final GlyphView glyph;
    private final Ui.Palette palette;
    private final int size;
    private boolean locked;

    public LockToggleView(Context context) {
        super(context);
        palette = Ui.palette(context);
        size = Ui.dp(context, 40f);
        setClickable(true);
        setFocusable(true);
        setSoundEffectsEnabled(false);
        glyph = new GlyphView(context, GlyphView.LOCK, palette.textPrimary);
        LayoutParams lp = new LayoutParams(Ui.dp(context, 20f), Ui.dp(context, 20f), Gravity.CENTER);
        addView(glyph, lp);
        setLocked(false);
    }

    public boolean isLocked() {
        return locked;
    }

    public void setLocked(boolean locked) {
        this.locked = locked;
        Drawable bg = locked
                ? Ui.oval(palette.accent)
                : Ui.oval(palette.controlBg);
        setBackground(Ui.ripple(Ui.alpha(palette.accent, 0.25f), bg));
        glyph.setType(locked ? GlyphView.LOCK : GlyphView.UNLOCK);
        glyph.setColor(locked ? 0xFFFFFFFF : palette.textPrimary);
        setContentDescription(locked ? "解锁媒体音量" : "锁定当前媒体音量");
        invalidate();
    }

    public int preferredSize() {
        return size;
    }

    @Override
    public CharSequence getAccessibilityClassName() {
        return "android.widget.ImageButton";
    }
}
