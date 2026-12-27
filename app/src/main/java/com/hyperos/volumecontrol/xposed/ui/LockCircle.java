package com.hyperos.volumecontrol.xposed.ui;

import android.content.Context;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.content.res.ColorStateList;
import android.widget.ImageView;

/**
 * White circular lock button that matches the stock mute / do-not-disturb buttons in the volume
 * panel's ringer area.
 */
public final class LockCircle extends ImageView {
    private static final String PLUGIN_PACKAGE = "miui.systemui.plugin";
    private Drawable offIcon;
    private Drawable onIcon;
    private boolean locked;

    public LockCircle(Context context) {
        super(context);
        GradientDrawable shape = new GradientDrawable();
        shape.setShape(GradientDrawable.OVAL);
        shape.setColor(0xFFFFFFFF);
        RippleDrawable ripple = new RippleDrawable(
                ColorStateList.valueOf(0x22000000), shape, null);
        setBackground(ripple);
        setScaleType(ScaleType.CENTER_INSIDE);
        int padding = dp(context, 13f);
        setPadding(padding, padding, padding, padding);
        setClickable(true);
        setFocusable(true);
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
        Drawable icon = locked ? onIcon : offIcon;
        int tint = locked ? 0xFF1B6EF3 : 0xFF1B1B1B;
        if (icon != null) {
            icon = icon.mutate();
            icon.setTint(tint);
        }
        setImageDrawable(icon);
        setContentDescription(locked ? "媒体音量已锁定，点按解锁" : "锁定媒体音量");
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
