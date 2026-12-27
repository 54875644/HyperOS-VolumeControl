package com.hyperos.volumecontrol.xposed;

import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.drawable.ColorDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;

import com.hyperos.volumecontrol.xposed.ui.VolumeBarPanelView;

/** Owns the menu shown from the MIUI volume panel's three-dot button. */
public final class VolumePanelHost {
    /** Navigation-bar panel type used by HyperOS's volume dialog; hidden from the public SDK. */
    private static final int TYPE_VOLUME_PANEL = 2020;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static volatile Dialog sDialog;

    private VolumePanelHost() {
    }

    public static void show(Context context, int windowType) {
        if (context == null) return;
        if (Looper.myLooper() != Looper.getMainLooper()) {
            MAIN.post(() -> show(context, windowType));
            return;
        }
        Dialog existing = sDialog;
        if (existing != null && existing.isShowing()) {
            return;
        }
        StateClient.fetchNow(context);
        final Dialog dialog = new Dialog(context, android.R.style.Theme_DeviceDefault_Dialog_NoActionBar);
        try {
            dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
            dialog.setCanceledOnTouchOutside(true);
            Window window = dialog.getWindow();
            if (window == null) throw new IllegalStateException("dialog has no window");
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.addFlags(WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                    | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                    | WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
            window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            window.setStatusBarColor(Color.TRANSPARENT);
            window.setNavigationBarColor(Color.TRANSPARENT);

            VolumeBarPanelView panel = new VolumeBarPanelView(context, dialog);
            dialog.setContentView(panel, new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            // IMPORTANT: setContentView() installs the decor and may overwrite the window's
            // width/height. Apply the full-screen attributes afterwards, like the native
            // VolumePanelDialogController does.
            WindowManager.LayoutParams lp = window.getAttributes();
            lp.type = windowType != 0 ? windowType : TYPE_VOLUME_PANEL;
            lp.gravity = Gravity.TOP;
            lp.width = ViewGroup.LayoutParams.MATCH_PARENT;
            lp.height = ViewGroup.LayoutParams.MATCH_PARENT;
            lp.format = PixelFormat.TRANSLUCENT;
            lp.windowAnimations = 0;
            setHiddenInt(lp, "extraFlags", 2, false);
            lp.setTitle("HyperVolumePanel");
            if (Build.VERSION.SDK_INT >= 28) {
                lp.layoutInDisplayCutoutMode = 1;
            }
            try {
                // Both fields are hidden from the public SDK. The native volume dialog marks
                // itself as a trusted overlay; do the same when the field exists on this build.
                int trusted = WindowManager.LayoutParams.class
                        .getField("PRIVATE_FLAG_TRUSTED_OVERLAY").getInt(null);
                setHiddenInt(lp, "privateFlags", trusted, true);
            } catch (Throwable ignored) {
            }
            window.setAttributes(lp);
            if (Build.VERSION.SDK_INT >= 30) {
                window.setDecorFitsSystemWindows(false);
            }
            dialog.setOnKeyListener((d, keyCode, event) -> {
                if (keyCode == android.view.KeyEvent.KEYCODE_BACK) {
                    d.dismiss();
                    return true;
                }
                return false;
            });
            dialog.setOnDismissListener(d -> {
                if (sDialog == d) sDialog = null;
            });
            sDialog = dialog;
            dialog.show();
            window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        } catch (Throwable t) {
            sDialog = null;
            try {
                dialog.dismiss();
            } catch (Throwable ignored) {
            }
            throw new RuntimeException("Unable to show volume panel", t);
        }
    }

    private static void setHiddenInt(Object target, String name, int value, boolean or) {
        try {
            java.lang.reflect.Field field = target.getClass().getDeclaredField(name);
            field.setAccessible(true);
            if (or) {
                field.setInt(target, field.getInt(target) | value);
            } else {
                field.setInt(target, value);
            }
        } catch (Throwable ignored) {
        }
    }

    public static void dismiss() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            MAIN.post(VolumePanelHost::dismiss);
            return;
        }
        Dialog dialog = sDialog;
        sDialog = null;
        if (dialog != null) {
            try {
                dialog.dismiss();
            } catch (Throwable ignored) {
            }
        }
    }
}
