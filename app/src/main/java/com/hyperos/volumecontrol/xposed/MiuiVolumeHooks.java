package com.hyperos.volumecontrol.xposed;

import android.content.Context;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;

import com.hyperos.volumecontrol.xposed.ui.LockCircle;
import com.hyperos.volumecontrol.xposed.ui.LockUi;
import com.hyperos.volumecontrol.xposed.ui.Ui;

import java.lang.reflect.Method;
import java.util.Map;

import io.github.libxposed.api.XposedInterface.Chain;
import io.github.libxposed.api.XposedInterface.ExceptionMode;
import io.github.libxposed.api.XposedInterface.Hooker;
import io.github.libxposed.api.XposedModule;

/**
 * Hooks the real HyperOS volume panel, which lives in {@code miui.systemui.plugin} inside
 * SystemUI. The panel is only ever extended: the stock columns, sizes, expand animation and
 * window stay in charge.
 */
public final class MiuiVolumeHooks {
    private static final String TAG = "VolumeControl/MIUI";
    private static final String VIEW = "com.android.systemui.miui.volume.MiuiVolumeDialogView";
    private static final String CONTROLLER =
            "com.android.systemui.miui.volume.VolumePanelViewController";
    private static final String COLUMN = "com.android.systemui.miui.volume.VolumeColumn";
    private static final String PLUGIN_INJECTOR = "com.miui.systemui.plugin.PluginInstanceInjector";
    private static final String PLUGIN_PACKAGE = "miui.systemui.plugin";
    private static final int MAX_DISCOVERY_ATTEMPTS = 120;

    private static final android.os.Handler MAIN =
            new android.os.Handler(android.os.Looper.getMainLooper());
    private static final Object LOCK = new Object();
    private static final Object LOCK_ROW_TAG = new Object();

    private static volatile XposedModule sModule;
    private static volatile ClassLoader sSystemUiLoader;
    private static volatile boolean sHooked;
    private static volatile boolean sLoaderHookInstalled;

    private MiuiVolumeHooks() {
    }

    public static void install(XposedModule module, ClassLoader systemUiLoader) {
        if (module == null || systemUiLoader == null) return;
        sModule = module;
        sSystemUiLoader = systemUiLoader;
        LockUi.init();
        installClassLoaderHook(module);
        tryHook(classLoaderFromInjector(systemUiLoader));
        retryDiscovery(0);
    }

    private static void installClassLoaderHook(XposedModule module) {
        if (sLoaderHookInstalled) return;
        sLoaderHookInstalled = true;
        try {
            Method loadClass = ClassLoader.class.getDeclaredMethod(
                    "loadClass", String.class, boolean.class);
            module.hook(loadClass).setExceptionMode(ExceptionMode.PROTECTIVE)
                    .intercept(new Hooker() {
                        @Override
                        public Object intercept(Chain chain) throws Throwable {
                            Object name = chain.getArg(0);
                            Object result = chain.proceed();
                            if (result instanceof Class && isTargetClass((String) name)) {
                                ClassLoader loader = ((Class<?>) result).getClassLoader();
                                if (loader != null) {
                                    MAIN.post(() -> tryHook(loader));
                                }
                            }
                            return result;
                        }
                    });
        } catch (Throwable t) {
            sLoaderHookInstalled = false;
            module.log(Log.WARN, TAG, "ClassLoader.loadClass hook unavailable", t);
        }
    }

    private static boolean isTargetClass(String name) {
        return VIEW.equals(name) || CONTROLLER.equals(name) || COLUMN.equals(name);
    }

    /** Poll the injector map as a fallback for plugins that loaded before the loader hook. */
    private static void retryDiscovery(int attempt) {
        if (sHooked) return;
        if (attempt >= MAX_DISCOVERY_ATTEMPTS) {
            warn("MIUI volume plugin classes not found after retries");
            return;
        }
        ClassLoader loader = classLoaderFromInjector(sSystemUiLoader);
        if (loader != null) tryHook(loader);
        if (!sHooked) {
            MAIN.postDelayed(() -> retryDiscovery(attempt + 1), 250L);
        }
    }

    private static ClassLoader classLoaderFromInjector(ClassLoader systemUiLoader) {
        if (systemUiLoader == null) return null;
        try {
            Class<?> injector = Class.forName(PLUGIN_INJECTOR, false, systemUiLoader);
            java.lang.reflect.Field f = Reflect.findField(injector, "sClassLoaders");
            if (f == null) return null;
            Object value = f.get(null);
            if (!(value instanceof Map)) return null;
            Map<?, ?> map = (Map<?, ?>) value;
            Object direct = map.get(PLUGIN_PACKAGE);
            if (direct instanceof ClassLoader && canLoadVolumeClasses((ClassLoader) direct)) {
                return (ClassLoader) direct;
            }
            for (Object candidate : map.values()) {
                if (candidate instanceof ClassLoader
                        && canLoadVolumeClasses((ClassLoader) candidate)) {
                    return (ClassLoader) candidate;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static boolean canLoadVolumeClasses(ClassLoader loader) {
        try {
            Class.forName(VIEW, false, loader);
            Class.forName(CONTROLLER, false, loader);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static void tryHook(ClassLoader pluginLoader) {
        if (pluginLoader == null || sHooked) return;
        synchronized (LOCK) {
            if (sHooked) return;
            try {
                Class<?> viewClass = Class.forName(VIEW, false, pluginLoader);
                Class<?> controllerClass = Class.forName(CONTROLLER, false, pluginLoader);
                Class<?> columnClass = Class.forName(COLUMN, false, pluginLoader);
                injectHooks(viewClass, controllerClass, columnClass);
                sHooked = true;
                if (sModule != null) {
                    sModule.log(Log.INFO, TAG, "MIUI volume plugin hooks installed: " + pluginLoader);
                }
            } catch (Throwable t) {
                if (sModule != null) {
                    sModule.log(Log.WARN, TAG, "MIUI volume plugin classes not available yet", t);
                }
            }
        }
    }

    private static void injectHooks(Class<?> viewClass, Class<?> controllerClass,
                                    Class<?> columnClass) {
        Method showView = Reflect.findMethodExact(viewClass, "showH", Runnable.class);
        if (showView != null) {
            hook(showView, new Hooker() {
                @Override
                public Object intercept(Chain chain) throws Throwable {
                    Object result = chain.proceed();
                    Object view = chain.getThisObject();
                    MAIN.post(() -> attachToView(view));
                    return result;
                }
            });
        } else {
            warn("MiuiVolumeDialogView.showH(Runnable) not found");
        }

        Method notifyAccessibility = Reflect.findMethodExact(
                viewClass, "notifyAccessibilityChanged", boolean.class);
        if (notifyAccessibility != null) {
            hook(notifyAccessibility, new Hooker() {
                @Override
                public Object intercept(Chain chain) throws Throwable {
                    Object result = chain.proceed();
                    Object view = chain.getThisObject();
                    MAIN.post(() -> attachToView(view));
                    return result;
                }
            });
        }

        // The stock three-dot button keeps its own behaviour: it opens the native expanded
        // panel. We only add our extra column afterwards.
        Method showController = Reflect.findMethodExact(controllerClass, "showH", int.class);
        if (showController != null) {
            hook(showController, new Hooker() {
                @Override
                public Object intercept(Chain chain) throws Throwable {
                    Object result = chain.proceed();
                    Object controller = chain.getThisObject();
                    NativeVolumeLock.setController(controller);
                    LockUi.refreshAll();
                    AppVolumeColumns.onPanelShown(controller);
                    return result;
                }
            });
        } else {
            warn("VolumePanelViewController.showH(int) not found");
        }

        Method expanded = Reflect.findMethodExact(controllerClass, "updateExpandedH",
                boolean.class, boolean.class, boolean.class);
        if (expanded != null) {
            hook(expanded, new Hooker() {
                @Override
                public Object intercept(Chain chain) throws Throwable {
                    Object result = chain.proceed();
                    Object controller = chain.getThisObject();
                    AppVolumeColumns.onExpandedChanged(controller);
                    return result;
                }
            });
        } else {
            warn("VolumePanelViewController.updateExpandedH not found");
        }

        Method updateColumn = Reflect.findMethodExact(
                controllerClass, "updateVolumeColumnH", columnClass);
        if (updateColumn != null) {
            hook(updateColumn, new Hooker() {
                @Override
                public Object intercept(Chain chain) throws Throwable {
                    Object result = chain.proceed();
                    Object column = chain.getArg(0);
                    try {
                        NativeVolumeLock.applyColumn(column);
                        AppVolumeColumns.onColumnUpdated(column);
                    } catch (Throwable ignored) {
                    }
                    return result;
                }
            });
        }
    }

    private static void hook(Method method, Hooker hooker) {
        XposedModule module = sModule;
        if (module == null) return;
        try {
            module.hook(method).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(hooker);
        } catch (Throwable t) {
            warn("Hook failed: " + method.getName(), t);
        }
    }

    /** Shared logging entry for the other hook helpers. */
    static void logInfo(String message) {
        XposedModule module = sModule;
        if (module != null) module.log(Log.INFO, TAG, message);
    }

    static void logWarning(String message) {
        logWarning(message, null);
    }

    static void logWarning(String message, Throwable t) {
        XposedModule module = sModule;
        if (module == null) return;
        if (t == null) {
            module.log(Log.WARN, TAG, message);
        } else {
            module.log(Log.WARN, TAG, message, t);
        }
    }

    private static void warn(String message) {
        logWarning(message);
    }

    private static void warn(String message, Throwable t) {
        logWarning(message, t);
    }

    private static boolean isNormalVolumePanelView(Object view) {
        Object cc = Reflect.getField(view, "isControlCenterPanel");
        if (Boolean.TRUE.equals(cc)) return false;
        Object needDialog = Reflect.getField(view, "mNeedShowDialog");
        return !Boolean.FALSE.equals(needDialog);
    }

    private static void attachToView(Object viewObject) {
        if (!(viewObject instanceof View)) return;
        View view = (View) viewObject;
        if (!isNormalVolumePanelView(view)) return;
        try {
            installLockRow(view);
            LockUi.init();
        } catch (Throwable t) {
            warn("Unable to attach lock row to MIUI volume panel", t);
        }
    }

    /**
     * Adds the lock capsule as an extra row of the native ringer area, i.e. directly under the
     * collapsed column and above the stock mute / do-not-disturb buttons. It is a real child of
     * the panel, so it receives touches like any other native button.
     */
    private static void installLockRow(View volumeView) {
        ViewGroup ringer = ringerModeLayout(volumeView);
        if (ringer == null) {
            warn("MiuiRingerModeLayout not found; lock row skipped");
            return;
        }
        View existing = ringer.findViewWithTag(LOCK_ROW_TAG);
        if (existing instanceof ViewGroup) {
            View child = ((ViewGroup) existing).getChildAt(0);
            if (child instanceof LockCircle) {
                LockUi.register((LockCircle) child);
                return;
            }
        }
        Context context = volumeView.getContext();
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(android.view.Gravity.CENTER_HORIZONTAL);
        row.setTag(LOCK_ROW_TAG);
        int size = Ui.dp(context, 48f);
        int height = Ui.dp(context, 48f);
        int top = Ui.dp(context, 6f);
        int bottom = Ui.dp(context, 2f);
        ViewGroup.LayoutParams rowLp;
        if (ringer instanceof LinearLayout) {
            LinearLayout.LayoutParams linear = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, height);
            linear.topMargin = top;
            linear.bottomMargin = bottom;
            rowLp = linear;
        } else {
            rowLp = new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, height);
        }

        LockCircle lock = new LockCircle(context);
        lock.setOnClickListener(v -> LockUi.toggleLock(v.getContext()));
        row.addView(lock, new LinearLayout.LayoutParams(size, size));

        ringer.addView(row, 0, rowLp);
        LockUi.register(lock);
        resizePanel(volumeView);
    }

    /** Re-runs the native size calculation so the added row fits inside the panel. */
    public static void resizePanel(View anchor) {
        if (anchor == null) return;
        View current = anchor;
        for (int i = 0; i < 8 && current != null; i++) {
            if (VIEW.equals(current.getClass().getName())) {
                try {
                    Method update = Reflect.findMethodExact(current.getClass(),
                            "updateVolumePanelSize");
                    if (update != null) update.invoke(current);
                } catch (Throwable ignored) {
                }
                return;
            }
            Object parent = current.getParent();
            current = parent instanceof View ? (View) parent : null;
        }
    }

    private static ViewGroup ringerModeLayout(View volumeView) {
        try {
            Method method = Reflect.findMethodExact(volumeView.getClass(), "getRingerModeLayout");
            if (method != null) {
                Object result = method.invoke(volumeView);
                if (result instanceof ViewGroup) return (ViewGroup) result;
            }
        } catch (Throwable ignored) {
        }
        Object field = Reflect.getField(volumeView, "mRingerModeLayout");
        if (field instanceof ViewGroup) return (ViewGroup) field;
        if (field instanceof View) {
            Object parent = ((View) field).getParent();
            if (parent instanceof ViewGroup) return (ViewGroup) parent;
        }
        View found = volumeView.findViewById(0x7f0a02df);
        return found instanceof ViewGroup ? (ViewGroup) found : null;
    }
}
