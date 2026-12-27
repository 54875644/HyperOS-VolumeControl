package com.hyperos.volumecontrol.xposed.ui;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.TextView;

/**
 * Lock toggle drawn as the same white capsule the stock ringer rows use, so it reads as part of
 * the system panel instead of a foreign control.
 */
public final class LockPill extends TextView {
    private static final String PLUGIN_PACKAGE = "miui.systemui.plugin";
    private Drawable offIcon;
    private Drawable onIcon;
    private boolean locked;
    private int textColor;

    public LockPill(Context context) {
        super(context);
        setGravity(Gravity.CENTER);
        setSingleLine(true);
        setIncludeFontPadding(false);
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        setCompoundDrawablePadding(dp(context, 6f));
        setClickable(true);
        setFocusable(true);
        boolean night = (context.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        textColor = night ? 0xFFF2F2F2 : 0xFF1B1B1B;
        setTextColor(textColor);
        setBackground(background(night));
        offIcon = pluginDrawable(context, "ic_device_lock_off");
        onIcon = pluginDrawable(context, "ic_device_lock_on");
        apply();
    }

    public void setLocked(boolean value) {
        if (locked == value) return;
        locked = value;
        apply();
    }

    public boolean isLocked() {
        return locked;
    }

    private void apply() {
        setText(locked ? "媒体音量已锁定 · 点按解锁" : "锁定媒体音量");
        Drawable icon = locked ? onIcon : offIcon;
        if (icon != null) {
            icon = icon.mutate();
            icon.setTint(textColor);
        }
        setCompoundDrawablesRelativeWithIntrinsicBounds(icon, null, null, null);
    }

    private GradientDrawable background(boolean night) {
        GradientDrawable shape = new GradientDrawable();
        shape.setShape(GradientDrawable.RECTANGLE);
        shape.setCornerRadius(dp(getContext(), 20f));
        shape.setColor(night ? 0x2EFFFFFF : 0xF2FFFFFF);
        return shape;
    }

    private static Drawable pluginDrawable(Context context, String name) {
        try {
            int id = context.getResources().getIdentifier(name, "drawable", PLUGIN_PACKAGE);
            if (id != 0) return context.getDrawable(id);
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static int dp(Context context, float value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }
}
