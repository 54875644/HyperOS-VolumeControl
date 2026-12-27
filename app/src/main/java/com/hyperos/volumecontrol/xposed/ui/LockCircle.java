package com.hyperos.volumecontrol.xposed.ui;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;

/**
 * Horizontal white capsule button that matches the stock silent / do-not-disturb buttons in the
 * HyperOS volume panel (58 x 40 dp, 20 dp corner radius, 28 dp icon).
 */
public final class LockCircle extends FrameLayout {
    private static final String PLUGIN_PACKAGE = "miui.systemui.plugin";
    private static final int TINT_OFF = 0xFF1B1B1B;
    private static final int TINT_ON = 0xFF3482FF;

    private final ImageView iconView;
    private Drawable offIcon;
    private Drawable onIcon;
    private boolean locked;

    public LockCircle(Context context) {
        super(context);
        GradientDrawable shape = new GradientDrawable();
        shape.setShape(GradientDrawable.RECTANGLE);
        shape.setColor(0xFFFFFFFF);
        shape.setCornerRadius(dp(context, 20f));
        setBackground(new RippleDrawable(ColorStateList.valueOf(0x22000000), shape, null));
        setClickable(true);
        setFocusable(true);
        setClipChildren(false);

        iconView = new ImageView(context);
        iconView.setScaleType(ImageView.ScaleType.FIT_XY);
        iconView.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        int size = dp(context, 28f);
        addView(iconView, new LayoutParams(size, size, Gravity.CENTER));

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
        if (icon != null) {
            icon = icon.mutate();
            icon.setTint(locked ? TINT_ON : TINT_OFF);
        }
        iconView.setImageDrawable(icon);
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