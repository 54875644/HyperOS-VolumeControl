package com.hyperos.volumecontrol.xposed;

import android.content.Context;
import android.media.AudioManager;
import android.util.Log;

import com.hyperos.volumecontrol.shared.VolumeState;
import com.hyperos.volumecontrol.xposed.ui.LockUi;

import java.lang.reflect.Method;

import io.github.libxposed.api.XposedInterface.Chain;
import io.github.libxposed.api.XposedInterface.ExceptionMode;
import io.github.libxposed.api.XposedInterface.Hooker;
import io.github.libxposed.api.XposedModule;

/** Hooks installed inside com.android.systemui. */
public final class SystemUiHooks {
    private static final String TAG = "VolumeControl/SystemUI";
    private static volatile boolean sInstalled;

    private SystemUiHooks() {
    }

    public static void install(XposedModule module, ClassLoader cl) {
        if (sInstalled) return;
        sInstalled = true;
        LockUi.init();

        // Install the bridge as early as possible. On some boots the application callback fires
        // before a usable Context is visible to onPackageLoaded, so every below path is idempotent.
        installSafely(module, "initialize StateClient", () -> initializeFromProcess(module, cl));
        installSafely(module, "SystemUIApplication.attachBaseContext",
                () -> hookApplicationAttach(module, cl));
        installSafely(module, "SystemUIApplication.onCreate",
                () -> hookApplicationCreate(module, cl));
        installSafely(module, "AudioManager.setStreamVolume",
                () -> hookSetStreamVolume(module, cl));
        installSafely(module, "MIUI volume panel", () -> MiuiVolumeHooks.install(module, cl));
        module.log(Log.INFO, TAG, "SystemUI hooks installed");
    }

    private static void installSafely(XposedModule module, String name, Runnable action) {
        try {
            action.run();
        } catch (Throwable t) {
            module.log(Log.WARN, TAG, "Hook install failed: " + name, t);
        }
    }

    private static void initializeFromProcess(XposedModule module, ClassLoader cl) {
        boolean found = false;
        try {
            Class<?> at = Reflect.loadClass(cl, "android.app.ActivityThread");
            Method current = Reflect.findMethodExact(at, "currentActivityThread");
            Object thread = current == null ? null : current.invoke(null);
            if (thread == null) return;
            Object context = null;
            Method getSystemContext = Reflect.findMethodExact(thread.getClass(), "getSystemContext");
            if (getSystemContext != null) context = getSystemContext.invoke(thread);
            if (!(context instanceof Context)) {
                Method getApplication = Reflect.findMethodExact(thread.getClass(), "getApplication");
                if (getApplication != null) context = getApplication.invoke(thread);
            }
            if (context instanceof Context) {
                ensureState((Context) context);
                found = true;
            }
        } catch (Throwable ignored) {
        }
        module.log(Log.INFO, TAG, found
                ? "SystemUI bridge initialized from ActivityThread context"
                : "SystemUI ActivityThread context not ready yet");
    }

    private static void ensureState(Context context) {
        if (context == null) return;
        try {
            StateClient.ensureStarted(context, com.hyperos.volumecontrol.shared.Bridge.TAG_SYSTEMUI);
            // Force a fresh pull when the panel/process becomes available. This also repairs the
            // status if the first call raced the provider process starting up.
            StateClient.refreshAsync();
            LockUi.init();
        } catch (Throwable ignored) {
        }
    }

    private static void hookApplicationAttach(XposedModule module, ClassLoader cl) {
        Class<?> cls = Reflect.loadClass(cl, "com.android.systemui.SystemUIApplication");
        if (cls == null) return;
        Method attach = Reflect.findMethodExact(cls, "attachBaseContext", Context.class);
        if (attach == null) {
            module.log(Log.WARN, TAG, "SystemUIApplication.attachBaseContext not found");
            return;
        }
        module.hook(attach).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(new Hooker() {
            @Override
            public Object intercept(Chain chain) throws Throwable {
                Object result = chain.proceed();
                try {
                    Object context = chain.getArg(0);
                    if (context instanceof Context) ensureState((Context) context);
                } catch (Throwable ignored) {
                }
                return result;
            }
        });
    }

    private static void hookApplicationCreate(XposedModule module, ClassLoader cl) {
        Class<?> cls = Reflect.loadClass(cl, "com.android.systemui.SystemUIApplication");
        if (cls == null) return;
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
                    Object app = chain.getThisObject();
                    if (app instanceof Context) ensureState((Context) app);
                } catch (Throwable ignored) {
                }
                return result;
            }
        });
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
                    VolumeState cached = StateClient.get();
                    if (cached.enabled && cached.locked
                            && streamType == AudioManager.STREAM_MUSIC
                            && isVolumeUiStack()) {
                        Context context = null;
                        Object audioManager = chain.getThisObject();
                        Object candidate = Reflect.getField(audioManager, "mContext");
                        if (candidate instanceof Context) context = (Context) candidate;
                        VolumeState fresh = StateClient.fetchNow(context);
                        // Fail open when the provider is unreachable. Keeping a stale lock after
                        // the user unchecked it is much worse than briefly allowing an adjustment.
                        if (fresh == null || !fresh.enabled || !fresh.locked) {
                            return chain.proceed();
                        }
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
                        || cls.startsWith("com.android.systemui.miui.volume.")
                        || cls.startsWith("com.hyperos.volumecontrol.xposed.")
                        || cls.startsWith("com.android.settingslib.volume.")) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }
}
