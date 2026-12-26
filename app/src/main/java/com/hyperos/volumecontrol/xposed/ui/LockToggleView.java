package com.hyperos.volumecontrol.xposed.ui;

import android.content.Context;
import android.content.res.Resources;
import android.graphics.drawable.Drawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.FrameLayout;

/** Lock toggle placed under the three-dot button in the system volume dialog. */
public final class LockToggleView extends FrameLayout {
    private final GlyphView glyph;
    private final int accent;
    private final int textColor;
    private final int size;
    private boolean locked;

    public LockToggleView(Context context) {
        super(context);
        Context styled = context;
        int accentColor = 0xFF3482FF;
        int primaryColor = 0xFF111114;
        try {
            TypedValue tv = new TypedValue();
            if (styled.getTheme().resolveAttribute(android.R.attr.colorAccent, tv, true)) {
                accentColor = resolveColor(styled, tv);
            }
            if (styled.getTheme().resolveAttribute(android.R.attr.textColorPrimary, tv, true)) {
                primaryColor = resolveColor(styled, tv);
            }
        } catch (Throwable ignored) {
        }
        accent = accentColor;
        textColor = primaryColor;
        size = Ui.dp(context, 40f);
        setClickable(true);
        setFocusable(true);
        setSoundEffectsEnabled(false);
        glyph = new GlyphView(context, GlyphView.LOCK, 0xFFFFFFFF);
        LayoutParams lp = new LayoutParams(Ui.dp(context, 20f), Ui.dp(context, 20f), Gravity.CENTER);
        addView(glyph, lp);
        setLocked(false);
    }

    private static int resolveColor(Context context, TypedValue tv) {
        if (tv.resourceId != 0) {
            try {
                return context.getColor(tv.resourceId);
            } catch (Throwable ignored) {
            }
        }
        return tv.data;
    }

    public boolean isLocked() {
        return locked;
    }

    public void setLocked(boolean locked) {
        this.locked = locked;
        Drawable bg = locked
                ? Ui.oval(accent)
                : Ui.oval(Ui.alpha(textColor, 0.14f));
        setBackground(Ui.ripple(Ui.alpha(accent, 0.25f), bg));
        glyph.setType(locked ? GlyphView.LOCK : GlyphView.UNLOCK);
        glyph.setColor(locked ? 0xFFFFFFFF : textColor);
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