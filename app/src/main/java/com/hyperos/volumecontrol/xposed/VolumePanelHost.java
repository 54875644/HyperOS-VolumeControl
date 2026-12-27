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

import com.hyperos.volumecontrol.xposed.ui.VolumePanelSheetView;

/** Owns the full-screen replacement shown when the MIUI volume panel's three-dot button is used. */
public final class VolumePanelHost {
    /** WindowManager.LayoutParams.TYPE_VOLUME_OVERLAY; hidden from the public SDK. */
    private static final int TYPE_VOLUME_OVERLAY = 2010;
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
        // Pull the current lock/settings synchronously before the first row is built.
        StateClient.fetchNow(context);
        final Dialog dialog = new Dialog(context, android.R.style.Theme_DeviceDefault_Dialog_NoActionBar);
        try {
            dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
            dialog.setCanceledOnTouchOutside(true);
            Window window = dialog.getWindow();
            if (window != null) {
                window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
                window.addFlags(WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                        | WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
                window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
                WindowManager.LayoutParams lp = window.getAttributes();
                lp.type = windowType != 0 ? windowType : TYPE_VOLUME_OVERLAY;
                lp.gravity = Gravity.BOTTOM;
                lp.width = ViewGroup.LayoutParams.MATCH_PARENT;
                lp.height = ViewGroup.LayoutParams.MATCH_PARENT;
                lp.format = PixelFormat.TRANSLUCENT;
                lp.windowAnimations = 0;
                window.setAttributes(lp);
                if (Build.VERSION.SDK_INT >= 30) {
                    window.setDecorFitsSystemWindows(false);
                }
                window.setStatusBarColor(Color.TRANSPARENT);
                window.setNavigationBarColor(Color.TRANSPARENT);
            }
            VolumePanelSheetView sheet = new VolumePanelSheetView(context, dialog);
            dialog.setContentView(sheet, new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            dialog.setOnDismissListener(d -> {
                if (sDialog == d) sDialog = null;
            });
            sDialog = dialog;
            dialog.show();
        } catch (Throwable t) {
            sDialog = null;
            try {
                dialog.dismiss();
            } catch (Throwable ignored) {
            }
            throw new RuntimeException("Unable to show volume panel", t);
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
