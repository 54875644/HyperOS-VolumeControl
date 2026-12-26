package com.hyperos.volumecontrol.xposed;

import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.media.AudioManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;

import com.hyperos.volumecontrol.shared.VolumeState;
import com.hyperos.volumecontrol.xposed.ui.LockUi;
import com.hyperos.volumecontrol.xposed.ui.VolumePanelSheetView;

import java.lang.reflect.Method;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

import io.github.libxposed.api.XposedInterface.Chain;
import io.github.libxposed.api.XposedInterface.ExceptionMode;
import io.github.libxposed.api.XposedInterface.Hooker;
import io.github.libxposed.api.XposedModule;

/** Hooks installed inside com.android.systemui. */
public final class SystemUiHooks {
    private static final String TAG = "VolumeControl/SystemUI";
    private static final int TAG_PANEL_REPLACED = 0x48564356; // marker kept on the sheet view, not window
    private static final Map<Dialog, Boolean> REPLACED =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static volatile boolean sInstalled;

    private SystemUiHooks() {
    }

    public static void install(XposedModule module, ClassLoader cl) {
        if (sInstalled) return;
        sInstalled = true;
        LockUi.init();
        installSafely(module, "SystemUIApplication.onCreate",
                () -> hookSystemUiApplication(module, cl));
        installSafely(module, "VolumeDialog.onCreate",
                () -> hookMainVolumeDialog(module, cl));
        installSafely(module, "VolumeDialogImpl.initDialog",
                () -> hookLegacyVolumeDialog(module, cl));
        installSafely(module, "Dialog.show",
                () -> hookDialogShow(module, cl));
        installSafely(module, "AudioManager.setStreamVolume",
                () -> hookSetStreamVolume(module, cl));
        module.log(Log.INFO, TAG, "SystemUI hooks installed");
    }

    private static void installSafely(XposedModule module, String name, Runnable action) {
        try {
            action.run();
        } catch (Throwable t) {
            module.log(Log.WARN, TAG, "Hook install failed: " + name, t);
        }
    }

    private static void hookSystemUiApplication(XposedModule module, ClassLoader cl) {
        Class<?> cls = Reflect.loadClass(cl, "com.android.systemui.SystemUIApplication");
        Method onCreate = Reflect.findMethod(cls, "onCreate", 0);
        if (onCreate == null) {
            module.log(Log.WARN, TAG, "SystemUIApplication.onCreate not found");
            return;
        }
        module.hook(onCreate).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(new Hooker() {
            @Override
            public Object intercept(Chain chain) throws Throwable {
                Object result = chain.proceed();
                try {
                    Context app = (Context) chain.getThisObject();
                    StateClient.ensureStarted(app, com.hyperos.volumecontrol.shared.Bridge.TAG_SYSTEMUI);
                    LockUi.init();
                } catch (Throwable ignored) {
                }
                return result;
            }
        });
    }

    private static void hookMainVolumeDialog(XposedModule module, ClassLoader cl) {
        Class<?> cls = Reflect.loadClass(cl, "com.android.systemui.volume.dialog.VolumeDialog");
        Method onCreate = Reflect.findMethodExact(cls, "onCreate", Bundle.class);
        if (onCreate == null) {
            module.log(Log.WARN, TAG, "volume.dialog.VolumeDialog.onCreate not found");
            return;
        }
        module.hook(onCreate).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(new Hooker() {
            @Override
            public Object intercept(Chain chain) throws Throwable {
                Object result = chain.proceed();
                try {
                    Dialog dialog = (Dialog) chain.getThisObject();
                    StateClient.ensureStarted(dialog.getContext(),
                            com.hyperos.volumecontrol.shared.Bridge.TAG_SYSTEMUI);
                    LockUi.onDialogShown(dialog);
                } catch (Throwable ignored) {
                }
                return result;
            }
        });
    }

    private static void hookLegacyVolumeDialog(XposedModule module, ClassLoader cl) {
        Class<?> cls = Reflect.loadClass(cl, "com.android.systemui.volume.VolumeDialogImpl");
        Method initDialog = Reflect.findMethod(cls, "initDialog", 1);
        if (initDialog == null) return;
        module.hook(initDialog).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(new Hooker() {
            @Override
            public Object intercept(Chain chain) throws Throwable {
                Object result = chain.proceed();
                try {
                    Object dialogObj = Reflect.getField(chain.getThisObject(), "mDialog");
                    if (dialogObj instanceof Dialog) {
                        Dialog dialog = (Dialog) dialogObj;
                        StateClient.ensureStarted(dialog.getContext(),
                                com.hyperos.volumecontrol.shared.Bridge.TAG_SYSTEMUI);
                        LockUi.onDialogShown(dialog);
                    }
                } catch (Throwable ignored) {
                }
                return result;
            }
        });
    }

    private static void hookDialogShow(XposedModule module, ClassLoader cl) {
        Class<?> dialogCls = Reflect.loadClass(cl, "android.app.Dialog");
        Method show = Reflect.findMethod(dialogCls, "show", 0);
        if (show == null) return;
        module.hook(show).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(new Hooker() {
            @Override
            public Object intercept(Chain chain) throws Throwable {
                Object result = chain.proceed();
                try {
                    Object obj = chain.getThisObject();
                    if (!(obj instanceof Dialog)) return result;
                    Dialog dialog = (Dialog) obj;
                    Context ctx = dialog.getContext();
                    if (ctx == null) return result;
                    StateClient.ensureStarted(ctx,
                            com.hyperos.volumecontrol.shared.Bridge.TAG_SYSTEMUI);
                    StateClient.refreshIfNeeded();
                    if (LockUi.isVolumeDialog(dialog)) {
                        LockUi.onDialogShown(dialog);
                        return result;
                    }
                    VolumeState state = StateClient.get();
                    if (state.enabled && isVolumeNavigatorStack(dialog) && !REPLACED.containsKey(dialog)) {
                        REPLACED.put(dialog, Boolean.TRUE);
                        schedulePanelReplacement(dialog);
                    }
                } catch (Throwable t) {
                    module.log(Log.WARN, TAG, "Dialog.show post hook failed", t);
                }
                return result;
            }
        });
    }

    private static boolean isVolumeNavigatorStack(Dialog dialog) {
        try {
            StackTraceElement[] trace = Thread.currentThread().getStackTrace();
            for (StackTraceElement e : trace) {
                String cls = e.getClassName();
                if (cls.contains("com.android.systemui.volume.ui.navigation.VolumeNavigator")) {
                    return true;
                }
                if (cls.contains("com.android.systemui.volume.VolumePanelDialog")) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /**
     * The system's three-dot bottom sheet sets its OnDismissListener (which clears
     * VolumePanelGlobalStateInteractor.visible) from a Compose LaunchedEffect. Keep the original
     * window attached but invisible just long enough for that first composition to run, so the
     * listener survives when the Compose content is replaced by our framework-view sheet. Without
     * it the next three-dot tap would never reopen the panel.
     */
    private static void schedulePanelReplacement(Dialog dialog) {
        Window window = dialog.getWindow();
        if (window == null) return;
        try {
            window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            window.setDimAmount(0f);
        } catch (Throwable ignored) {
        }
        setWindowAlpha(window, 0f);
        final Handler handler = new Handler(Looper.getMainLooper());
        final int[] attempts = {0};
        final Runnable[] poll = new Runnable[1];
        poll[0] = new Runnable() {
            @Override
            public void run() {
                try {
                    if (!dialog.isShowing()) return;
                    Object dismissListener = Reflect.getField(dialog, "mOnDismissListener");
                    if (dismissListener == null) {
                        if (++attempts[0] < 24) {
                            handler.postDelayed(poll[0], 32L);
                            return;
                        }
                        // Safer to leave the stock panel usable than to break its reopen flow.
                        Window w = dialog.getWindow();
                        if (w != null) setWindowAlpha(w, 1f);
                        return;
                    }
                    applyPanelReplacement(dialog);
                } catch (Throwable t) {
                    Window w = dialog.getWindow();
                    if (w != null) setWindowAlpha(w, 1f);
                }
            }
        };
        handler.postDelayed(poll[0], 24L);
    }

    private static void setWindowAlpha(Window window, float alpha) {
        try {
            WindowManager.LayoutParams lp = window.getAttributes();
            lp.alpha = alpha;
            window.setAttributes(lp);
        } catch (Throwable ignored) {
        }
    }

    private static void applyPanelReplacement(Dialog dialog) {
        Window window = dialog.getWindow();
        if (window == null) return;
        Context ctx = dialog.getContext();
        VolumePanelSheetView sheet = new VolumePanelSheetView(ctx, dialog);
        try {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
            window.setDimAmount(0f);
            window.setGravity(Gravity.BOTTOM);
            window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                window.setDecorFitsSystemWindows(false);
            }
            window.setStatusBarColor(Color.TRANSPARENT);
            window.setNavigationBarColor(Color.TRANSPARENT);
        } catch (Throwable ignored) {
        }
        try {
            ViewGroup content = window.findViewById(android.R.id.content);
            if (content != null) {
                content.removeAllViews();
                content.addView(sheet, new ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            } else {
                dialog.setContentView(sheet, new ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            }
            window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
            setWindowAlpha(window, 1f);
        } catch (Throwable t) {
            setWindowAlpha(window, 1f);
        }
    }

    private static void hookSetStreamVolume(XposedModule module, ClassLoader cl) {
        Class<?> cls = Reflect.loadClass(cl, "android.media.AudioManager");
        Method method = Reflect.findMethodExact(cls, "setStreamVolume", int.class, int.class, int.class);
        if (method == null) {
            module.log(Log.WARN, TAG, "AudioManager.setStreamVolume not found");
            return;
        }
        module.hook(method).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(new Hooker() {
            @Override
            public Object intercept(Chain chain) throws Throwable {
                try {
                    int streamType = (Integer) chain.getArg(0);
                    VolumeState state = StateClient.get();
                    if (state.enabled && state.locked && streamType == AudioManager.STREAM_MUSIC
                            && isVolumeUiStack()) {
                        return null;
                    }
                } catch (Throwable ignored) {
                }
                return chain.proceed();
            }
        });
    }

    private static boolean isVolumeUiStack() {
        try {
            for (StackTraceElement e : Thread.currentThread().getStackTrace()) {
                String cls = e.getClassName();
                if (cls.startsWith("com.android.systemui.volume.")
                        || cls.startsWith("com.android.settingslib.volume.")) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }
}