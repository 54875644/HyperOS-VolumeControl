package com.hyperos.volumecontrol.xposed;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.util.Log;

import com.hyperos.volumecontrol.shared.VolumeState;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

import io.github.libxposed.api.XposedInterface.Chain;
import io.github.libxposed.api.XposedInterface.ExceptionMode;
import io.github.libxposed.api.XposedInterface.Hooker;
import io.github.libxposed.api.XposedModule;

/**
 * system_server side of the media-volume lock.
 *
 * <p>Physical volume keys still reach AudioService, so the panel keeps opening; only the
 * adjustment direction for STREAM_MUSIC is turned into ADJUST_SAME. AudioService still calls
 * sendVolumeUpdate(), which posts the normal volume-changed UI callback.</p>
 */
public final class SystemServerHooks {
    private static final String TAG = "VolumeControl/System";
    private static volatile Context sContext;
    private static volatile boolean sInstalled;
    private static volatile long sLastBlockLog;

    private SystemServerHooks() {
    }

    public static void install(XposedModule module, ClassLoader cl) {
        if (sInstalled) return;
        sInstalled = true;
        int hooked = 0;
        hooked += hookAudioService(module, cl);
        hooked += hookMediaSessionRecord(module, cl);
        hooked += hookAudioServiceReady(module, cl);
        try {
            Object ctx = currentSystemContext();
            if (ctx instanceof Context) startBridge((Context) ctx);
        } catch (Throwable ignored) {
        }
        try {
            hookSystemContextInit(module, cl);
        } catch (Throwable ignored) {
        }
        module.log(Log.INFO, TAG, "system_server hooks installed: " + hooked);
    }

    private static Object currentSystemContext() {
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Method current = Reflect.findMethodExact(at, "currentActivityThread");
            Object thread = current == null ? null : current.invoke(null);
            return systemContextOf(thread);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object systemContextOf(Object thread) {
        if (thread == null) return null;
        try {
            Method getSystemContext = Reflect.findMethodExact(thread.getClass(), "getSystemContext");
            return getSystemContext == null ? null : getSystemContext.invoke(thread);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void startBridge(Context ctx) {
        if (ctx == null) return;
        Context app = ctx.getApplicationContext();
        sContext = app != null ? app : ctx;
        StateClient.ensureStarted(sContext, com.hyperos.volumecontrol.shared.Bridge.TAG_SYSTEM);
    }

    /** ActivityThread.systemMain() may run after onSystemServerStarting; grab the context then. */
    private static void hookSystemContextInit(XposedModule module, ClassLoader cl) {
        Class<?> at = Reflect.loadClass(cl, "android.app.ActivityThread");
        Method systemMain = Reflect.findMethodExact(at, "systemMain");
        if (systemMain == null) return;
        module.hook(systemMain).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(new Hooker() {
            @Override
            public Object intercept(Chain chain) throws Throwable {
                Object result = chain.proceed();
                try {
                    Object ctx = systemContextOf(result);
                    if (!(ctx instanceof Context)) ctx = currentSystemContext();
                    if (ctx instanceof Context) startBridge((Context) ctx);
                } catch (Throwable ignored) {
                }
                return result;
            }
        });
    }

    private static Context contextOf(Object self) {
        Context cached = sContext;
        if (cached != null) return cached;
        try {
            Object value = Reflect.getField(self, "mContext");
            if (value instanceof Context) {
                Context app = ((Context) value).getApplicationContext();
                sContext = app != null ? app : (Context) value;
                return sContext;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static boolean isLocked(Context context) {
        if (context == null) return false;
        try {
            // Read the provider first on every media adjustment. The previous version trusted the
            // cached "enabled" flag and only then did a 700 ms-throttled re-read; after the user
            // toggled the enhancement switch off/on, one missed notification left system_server
            // convinced the module was disabled, so the cache gate returned false forever and the
            // hardware keys bypassed a lock the UI still showed.
            VolumeState fresh = StateClient.fetchNow(context);
            if (fresh != null) return fresh.enabled && fresh.locked;
            VolumeState cached = StateClient.getSync(context);
            return cached != null && cached.enabled && cached.locked;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * AudioService.systemReady() runs after ActivityThread has created the system context. The
     * callback can be delivered before that on some boots, so use it to mark this process as
     * connected even when the early attempt above had no context.
     */
    private static int hookAudioServiceReady(XposedModule module, ClassLoader cl) {
        Class<?> cls = Reflect.loadClass(cl, "com.android.server.audio.AudioService");
        if (cls == null) return 0;
        Method ready = Reflect.findMethod(cls, "systemReady", 0);
        if (ready == null) {
            module.log(Log.WARN, TAG, "AudioService.systemReady not found");
            return 0;
        }
        module.hook(ready).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(new Hooker() {
            @Override
            public Object intercept(Chain chain) throws Throwable {
                Object result = chain.proceed();
                try {
                    Context ctx = contextOf(chain.getThisObject());
                    if (ctx != null) startBridge(ctx);
                } catch (Throwable ignored) {
                }
                return result;
            }
        });
        return 1;
    }

    private static int hookAudioService(XposedModule module, ClassLoader cl) {
        Class<?> cls = Reflect.loadClass(cl, "com.android.server.audio.AudioService");
        if (cls == null) {
            module.log(Log.WARN, TAG, "AudioService class not found");
            return 0;
        }
        List<Method> targets = findAdjustStreamVolumeMethods(cls);
        if (targets.isEmpty()) {
            module.log(Log.WARN, TAG, "AudioService.adjustStreamVolume not found");
            return 0;
        }
        int count = 0;
        for (Method target : targets) {
            try {
                module.hook(target).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(new Hooker() {
                    @Override
                    public Object intercept(Chain chain) throws Throwable {
                        try {
                            List<Object> args = chain.getArgs();
                            int stream = (Integer) args.get(0);
                            int direction = (Integer) args.get(1);
                            int flags = (Integer) args.get(2);
                            // Do not gate this on FLAG_FROM_KEY / FLAG_SHOW_UI: HyperOS does not
                            // always set both on the hardware-key path, and the user's lock is
                            // meant to block every media-stream adjustment, not only UI ones.
                            if (direction != AudioManager.ADJUST_SAME
                                    && stream == AudioManager.STREAM_MUSIC) {
                                Context ctx = contextOf(chain.getThisObject());
                                if (isLocked(ctx)) {
                                    if (System.currentTimeMillis() - sLastBlockLog > 1500L) {
                                        sLastBlockLog = System.currentTimeMillis();
                                        module.log(Log.INFO, TAG,
                                                "media lock: blocked adjust direction=" + direction
                                                        + " flags=" + flags);
                                    }
                                    List<Object> copy = new ArrayList<>(args);
                                    copy.set(1, AudioManager.ADJUST_SAME);
                                    return chain.proceed(copy.toArray());
                                }
                            }
                        } catch (Throwable ignored) {
                        }
                        return chain.proceed();
                    }
                });
                count++;
            } catch (Throwable t) {
                module.log(Log.WARN, TAG, "Hook adjustStreamVolume failed", t);
            }
        }
        return count;
    }

    private static List<Method> findAdjustStreamVolumeMethods(Class<?> cls) {
        List<Method> out = new ArrayList<>();
        for (Class<?> c = cls; c != null && c != Object.class; c = c.getSuperclass()) {
            for (Method m : c.getDeclaredMethods()) {
                if (!"adjustStreamVolume".equals(m.getName())) continue;
                Class<?>[] pt = m.getParameterTypes();
                if (pt.length >= 3 && pt[0] == int.class && pt[1] == int.class
                        && pt[2] == int.class) {
                    boolean duplicate = false;
                    for (Method existing : out) {
                        if (existing.getName().equals(m.getName())
                                && java.util.Arrays.equals(existing.getParameterTypes(),
                                m.getParameterTypes())) {
                            duplicate = true;
                            break;
                        }
                    }
                    if (!duplicate) out.add(m);
                }
            }
        }
        return out;
    }

    private static int hookMediaSessionRecord(XposedModule module, ClassLoader cl) {
        Class<?> cls = Reflect.loadClass(cl, "com.android.server.media.MediaSessionRecord");
        if (cls == null) {
            module.log(Log.WARN, TAG, "MediaSessionRecord class not found");
            return 0;
        }
        Method target = Reflect.findMethod(cls, "adjustVolume", 8);
        if (target == null) {
            module.log(Log.WARN, TAG, "MediaSessionRecord.adjustVolume(8) not found");
            return 0;
        }
        final Method getVolumeStream = Reflect.findMethodExact(cls, "getVolumeStream", AudioAttributes.class);
        module.hook(target).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(new Hooker() {
            @Override
            public Object intercept(Chain chain) throws Throwable {
                try {
                    List<Object> args = chain.getArgs();
                    // Android 16 signature:
                    // adjustVolume(int direction, int flags, String packageName,
                    //              String attributionTag, int uid, int pid,
                    //              boolean asSystemService, int keyEventMode)
                    // Index 4 is the uid here, not the boolean: find the flag by type instead
                    // of assuming the 5.x parameter order.
                    int direction = (Integer) args.get(0);
                    int flags = (Integer) args.get(1);
                    boolean asSystemService = false;
                    for (int i = 2; i < args.size(); i++) {
                        Object value = args.get(i);
                        if (value instanceof Boolean) {
                            asSystemService = (Boolean) value;
                            break;
                        }
                    }
                    // asSystemService marks the system volume-key dispatch. Do not require
                    // FLAG_SHOW_UI: the MediaController fallback can omit it.
                    if (asSystemService && direction != AudioManager.ADJUST_SAME) {
                        Object self = chain.getThisObject();
                        if (!isLocalPlayback(self)) {
                            return chain.proceed();
                        }
                        int stream = resolveVolumeStream(self, getVolumeStream);
                        if (stream == AudioManager.STREAM_MUSIC) {
                            Context ctx = contextOf(self);
                            if (isLocked(ctx)) {
                                if (System.currentTimeMillis() - sLastBlockLog > 1500L) {
                                    sLastBlockLog = System.currentTimeMillis();
                                    module.log(Log.INFO, TAG,
                                            "media lock: blocked session adjust flags=" + flags);
                                }
                                List<Object> copy = new ArrayList<>(args);
                                copy.set(0, AudioManager.ADJUST_SAME);
                                return chain.proceed(copy.toArray());
                            }
                        }
                    }
                } catch (Throwable ignored) {
                }
                return chain.proceed();
            }
        });
        return 1;
    }

    private static boolean isLocalPlayback(Object self) {
        try {
            Object type = Reflect.getField(self, "mVolumeType");
            if (type instanceof Integer) return ((Integer) type) == 0;
        } catch (Throwable ignored) {
        }
        return true;
    }

    private static int resolveVolumeStream(Object self, Method getVolumeStream) {
        try {
            Object attrs = Reflect.getField(self, "mAudioAttrs");
            if (getVolumeStream != null) {
                Object result = getVolumeStream.invoke(null, attrs);
                if (result instanceof Integer) return (Integer) result;
            }
        } catch (Throwable ignored) {
        }
        return AudioManager.STREAM_MUSIC;
    }
}
