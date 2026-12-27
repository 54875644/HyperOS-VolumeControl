package com.hyperos.volumecontrol.xposed.ui;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.content.res.ColorStateList;
import android.util.TypedValue;
import android.view.View;

/** Small Miuix-inspired visual toolkit implemented with framework Views only. */
public final class Ui {
    private Ui() {
    }

    public static final class Palette {
        public final boolean dark;
        public final int sheetBg;
        public final int cardBg;
        public final int textPrimary;
        public final int textSecondary;
        public final int accent;
        public final int track;
        public final int trackDisabled;
        public final int divider;
        public final int iconBg;
        public final int iconTint;
        public final int chipBg;
        public final int chipText;
        public final int handle;
        public final int buttonBg;
        public final int controlBg;

        private Palette(boolean dark, int sheetBg, int cardBg, int textPrimary, int textSecondary,
                        int accent, int track, int trackDisabled, int divider, int iconBg,
                        int iconTint, int chipBg, int chipText, int handle, int buttonBg,
                        int controlBg) {
            this.dark = dark;
            this.sheetBg = sheetBg;
            this.cardBg = cardBg;
            this.textPrimary = textPrimary;
            this.textSecondary = textSecondary;
            this.accent = accent;
            this.track = track;
            this.trackDisabled = trackDisabled;
            this.divider = divider;
            this.iconBg = iconBg;
            this.iconTint = iconTint;
            this.chipBg = chipBg;
            this.chipText = chipText;
            this.handle = handle;
            this.buttonBg = buttonBg;
            this.controlBg = controlBg;
        }
    }

    public static Palette palette(Context context) {
        boolean dark = (context.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        if (dark) {
            // Miuix dark color roles: primary, surface, secondary, slider, tertiary.
            return new Palette(
                    true,
                    0xFF242424,
                    0xFF292929,
                    0xFFF2F2F2,
                    0xB3FFFFFF,
                    0xFF277AF7,
                    0x26FFFFFF,
                    0x1AFFFFFF,
                    0xFF393939,
                    0xFF2B3B54,
                    0xFF4788FF,
                    0xFF2B3B54,
                    0xFF99C7F1,
                    0xFF4F4F4F,
                    0xFF2A2A2A,
                    0xFF3A3A3A);
        }
        // Miuix light color roles.
        return new Palette(
                false,
                0xFFF7F7F9,
                0xFFFFFFFF,
                0xFF000000,
                0xFF8C93B0,
                0xFF3482FF,
                0x0F000000,
                0x1A000000,
                0xFFE0E0E0,
                0xFFEAF2FF,
                0xFF3482FF,
                0xFFEAF2FF,
                0xFF3482FF,
                0xFFD9D9D9,
                0xFFE8E8E8,
                0xFFF0F0F3);
    }

    /**
     * Returns a context that can safely call getSystemService(). Plugin contexts
     * (PluginContextWrapper) return null from getApplicationContext(), so fall back to the
     * context itself instead of dereferencing null.
     */
    public static Context safeApp(Context context) {
        if (context == null) return null;
        try {
            Context app = context.getApplicationContext();
            return app != null ? app : context;
        } catch (Throwable ignored) {
            return context;
        }
    }

    public static int dp(Context context, float value) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value,
                context.getResources().getDisplayMetrics()));
    }

    public static float sp(Context context, float value) {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value,
                context.getResources().getDisplayMetrics());
    }

    public static Typeface typeface(int weight) {
        if (weight >= 700) return Typeface.create("sans-serif", Typeface.BOLD);
        if (weight >= 500) return Typeface.create("sans-serif-medium", Typeface.NORMAL);
        return Typeface.create("sans-serif", Typeface.NORMAL);
    }

    public static GradientDrawable rounded(int color, float radiusPx) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.RECTANGLE);
        d.setColor(color);
        d.setCornerRadius(radiusPx);
        return d;
    }

    public static GradientDrawable topRounded(int color, float radiusPx) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.RECTANGLE);
        d.setColor(color);
        d.setCornerRadii(new float[]{radiusPx, radiusPx, radiusPx, radiusPx, 0f, 0f, 0f, 0f});
        return d;
    }

    public static GradientDrawable stroked(int fill, int strokeColor, float strokePx, float radiusPx) {
        GradientDrawable d = rounded(fill, radiusPx);
        d.setStroke(Math.max(1, Math.round(strokePx)), strokeColor);
        return d;
    }

    public static GradientDrawable oval(int color) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(color);
        return d;
    }

    public static Drawable ripple(int rippleColor, Drawable content) {
        return new RippleDrawable(ColorStateList.valueOf(rippleColor), content, null);
    }

    public static void pressable(View view, int rippleColor, Drawable content) {
        view.setBackground(ripple(rippleColor, content));
        view.setClickable(true);
        view.setFocusable(true);
    }

    public static int alpha(int color, float alpha) {
        int a = Math.round(Color.alpha(color) * Math.max(0f, Math.min(1f, alpha)));
        return Color.argb(a, Color.red(color), Color.green(color), Color.blue(color));
    }
}
