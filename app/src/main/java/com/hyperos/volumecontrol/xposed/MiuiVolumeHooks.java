package com.hyperos.volumecontrol.xposed;

import android.content.Context;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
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
    private static final String RINGER =
            "com.android.systemui.miui.volume.MiuiRingerModeLayout";
    private static final String PLUGIN_INJECTOR = "com.miui.systemui.plugin.PluginInstanceInjector";
    private static final String PLUGIN_PACKAGE = "miui.systemui.plugin";
    private static final int MAX_DISCOVERY_ATTEMPTS = 120;

    private static final android.os.Handler MAIN =
            new android.os.Handler(android.os.Looper.getMainLooper());
    private static final Object LOCK = new Object();
    private static final Object LOCK_ROW_TAG = new Object();
    private static final Object LOCK_DIVIDER_TAG = new Object();

    private static volatile XposedModule sModule;
    private static volatile ClassLoader sSystemUiLoader;
    private static volatile boolean sHooked;
    private static volatile boolean sLoaderHookInstalled;
    private static volatile boolean sHiddenApiTried;

    private MiuiVolumeHooks() {
    }

    /**
     * HyperOS adds getPlayerVolume(String) / setPlayerVolume(AudioPlaybackConfiguration, float)
     * to AudioManager as hidden framework methods. They are not in AOSP's SDK stubs, so make
     * sure reflection on them is allowed in the SystemUI process. This is the well-known
     * VMRuntime.setHiddenApiExemptions("L") bootstrap; if a ROM blocks it the call fails
     * harmlessly and the reflection lookup is simply logged as unavailable.
     */
    private static void exemptHiddenApiOnce() {
        if (sHiddenApiTried) return;
        sHiddenApiTried = true;
        try {
            Method forName = Class.class.getDeclaredMethod("forName", String.class);
            Method getDeclaredMethod = Class.class.getDeclaredMethod(
                    "getDeclaredMethod", String.class, Class[].class);
            Class<?> vmRuntime = (Class<?>) forName.invoke(null, "dalvik.system.VMRuntime");
            Method getRuntime = (Method) getDeclaredMethod.invoke(
                    vmRuntime, "getRuntime", (Object) null);
            // The third argument of Method.invoke is the varargs array itself: it must be
            // (Object) new Class[]{String[].class}, not an Object[] wrapper.
            Method setExemptions = (Method) getDeclaredMethod.invoke(
                    vmRuntime, "setHiddenApiExemptions", (Object) new Class[]{String[].class});
            if (getRuntime != null && setExemptions != null) {
                Object runtime = getRuntime.invoke(null);
                setExemptions.invoke(runtime, (Object) new String[]{"L"});
                logInfo("hidden API exemptions installed for AudioManager player-volume methods");
            }
        } catch (Throwable t) {
            logInfo("hidden API exemption bootstrap unavailable: " + t);
        }
    }

    public static void install(XposedModule module, ClassLoader systemUiLoader) {
        if (module == null || systemUiLoader == null) return;
        sModule = module;
        sSystemUiLoader = systemUiLoader;
        exemptHiddenApiOnce();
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
                Class<?> ringerClass = null;
                try {
                    ringerClass = Class.forName(RINGER, false, pluginLoader);
                } catch (Throwable ignored) {
                }
                AppVolumeColumns.setColumnClass(columnClass);
                injectHooks(viewClass, controllerClass, columnClass, ringerClass);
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
                                    Class<?> columnClass, Class<?> ringerClass) {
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
                    Object arg = chain.getArg(0);
                    if (Boolean.FALSE.equals(arg)) {
                        try {
                            AppVolumeColumns.prepareCollapse();
                        } catch (Throwable ignored) {
                        }
                    }
                    Object result = chain.proceed();
                    Object controller = chain.getThisObject();
                    try {
                        Object value = Reflect.getField(controller, "mExpanded");
                        if (value instanceof Boolean) LockUi.setExpanded((Boolean) value);
                    } catch (Throwable ignored) {
                    }
                    AppVolumeColumns.onExpandedChanged(controller);
                    return result;
                }
            });
        } else {
            warn("VolumePanelViewController.updateExpandedH not found");
        }

        // updateColumnH(VolumeColumn) is the native pass that re-applies setSize() to every
        // stock column; re-apply our narrowed widths after it runs.
        Method updateColumnLayout = Reflect.findMethodExact(
                controllerClass, "updateColumnH", columnClass);
        if (updateColumnLayout != null) {
            hook(updateColumnLayout, new Hooker() {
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
                    } catch (Throwable ignored) {
                    }
                    return result;
                }
            });
        }

        if (ringerClass != null) {
            Method ringerExpanded = Reflect.findMethodExact(
                    ringerClass, "updateExpandedH", boolean.class);
            if (ringerExpanded != null) {
                hook(ringerExpanded, new Hooker() {
                    @Override
                    public Object intercept(Chain chain) throws Throwable {
                        Object result = chain.proceed();
                        try {
                            LockUi.setExpanded(Boolean.TRUE.equals(chain.getArg(0)));
                        } catch (Throwable ignored) {
                        }
                        return result;
                    }
                });
            }
        }

        // Hook the plugin's own touch dispatcher (declared in ExpandCollapseLinearLayout, the
        // superclass of MiuiVolumeDialogView) instead of View.dispatchTouchEvent, which would
        // affect every View in the SystemUI process.
        Class<?> touchClass = viewClass.getSuperclass();
        if (touchClass != null) {
            Method interceptTouch = Reflect.findMethodExact(
                    touchClass, "onInterceptTouchEvent", MotionEvent.class);
            if (interceptTouch != null && interceptTouch.getDeclaringClass() == touchClass) {
                hook(interceptTouch, new Hooker() {
                    @Override
                    public Object intercept(Chain chain) throws Throwable {
                        Object result = chain.proceed();
                        Object event = chain.getArg(0);
                        if (event instanceof MotionEvent) {
                            try {
                                AppVolumeColumns.handleTouch((MotionEvent) event);
                            } catch (Throwable ignored) {
                            }
                        }
                        return result;
                    }
                });
            }
        }

        // A swipe that starts on a slider is dispatched to MiuiVolumeSeekBar first. The panel
        // container may never see the MOVE/UP pair once the seekbar owns the gesture, which is
        // why tapping the page dots worked but swiping did not. Feed the same gesture tracker
        // from the seekbar's own dispatcher as well; it only records dx/dy and commits on UP.
        Class<?> seekBarClass = Reflect.loadClass(viewClass.getClassLoader(),
                "com.android.systemui.miui.volume.MiuiVolumeSeekBar");
        Method seekTouch = Reflect.findMethodExact(seekBarClass, "dispatchTouchEvent",
                MotionEvent.class);
        if (seekTouch != null && seekBarClass != null
                && seekTouch.getDeclaringClass() == seekBarClass) {
            hook(seekTouch, new Hooker() {
                @Override
                public Object intercept(Chain chain) throws Throwable {
                    Object event = chain.getArg(0);
                    if (event instanceof MotionEvent) {
                        try {
                            AppVolumeColumns.handleTouch((MotionEvent) event);
                        } catch (Throwable ignored) {
                        }
                    }
                    return chain.proceed();
                }
            });
        } else {
            logWarning("MiuiVolumeSeekBar.dispatchTouchEvent not found; slider swipe stays native");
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
    public static void logInfo(String message) {
        XposedModule module = sModule;
        if (module != null) module.log(Log.INFO, TAG, message);
    }

    public static void logWarning(String message) {
        logWarning(message, null);
    }

    public static void logWarning(String message, Throwable t) {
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
     * Adds the lock capsule as the first row of the stock vertical ringer button column
     * (miui_ringer_btn_layout), above the stock mute / do-not-disturb capsules. The spacer after
     * it mirrors the stock 10 dp gap so the collapsed wrap_content panel simply grows by one
     * capsule. In the expanded state the capsule and its spacer are hidden again.
     */
    private static void installLockRow(View volumeView) {
        ViewGroup ringer = ringerModeLayout(volumeView);
        if (ringer == null) {
            warn("MiuiRingerModeLayout not found; lock row skipped");
            return;
        }
        ViewGroup buttonLayout = buttonLayout(ringer);
        if (buttonLayout == null) {
            warn("miui_ringer_btn_layout not found; lock row skipped");
            return;
        }
        LockUi.setExpanded(isDialogExpanded(volumeView));
        View existing = buttonLayout.findViewWithTag(LOCK_ROW_TAG);
        if (existing instanceof LockCircle) {
            View divider = buttonLayout.findViewWithTag(LOCK_DIVIDER_TAG);
            LockUi.register((LockCircle) existing, divider);
            return;
        }

        Context context = buttonLayout.getContext();
        LockCircle lock = new LockCircle(context);
        lock.setTag(LOCK_ROW_TAG);
        lock.setOnClickListener(v -> LockUi.toggleLock(v.getContext()));

        View divider = new View(context);
        divider.setTag(LOCK_DIVIDER_TAG);
        divider.setBackgroundColor(0x00000000);
        divider.setClickable(false);
        divider.setFocusable(false);
        divider.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);

        ViewGroup.LayoutParams lockLp;
        ViewGroup.LayoutParams dividerLp;
        if (buttonLayout instanceof LinearLayout) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    Ui.dp(context, 58f), Ui.dp(context, 40f));
            lp.gravity = Gravity.CENTER_HORIZONTAL;
            lockLp = lp;
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                    1, Ui.dp(context, 10f));
            dlp.gravity = Gravity.CENTER_HORIZONTAL;
            dividerLp = dlp;
        } else {
            lockLp = new ViewGroup.LayoutParams(Ui.dp(context, 58f), Ui.dp(context, 40f));
            dividerLp = new ViewGroup.LayoutParams(1, Ui.dp(context, 10f));
        }

        buttonLayout.addView(lock, 0, lockLp);
        buttonLayout.addView(divider, 1, dividerLp);
        LockUi.register(lock, divider);
        logInfo("lock capsule installed in miui_ringer_btn_layout");
    }

    private static ViewGroup buttonLayout(ViewGroup ringer) {
        Context context = ringer.getContext();
        int id = pluginId(context, "miui_ringer_btn_layout");
        if (id != 0) {
            View found = ringer.findViewById(id);
            if (found instanceof ViewGroup) return (ViewGroup) found;
        }
        // Fallback: the stock silence button include (ringer_layout) is a direct child of the
        // vertical button column.
        int ringerId = pluginId(context, "ringer_layout");
        if (ringerId != 0) {
            View ringerButton = ringer.findViewById(ringerId);
            if (ringerButton != null) {
                Object parent = ringerButton.getParent();
                if (parent instanceof ViewGroup) return (ViewGroup) parent;
            }
        }
        return null;
    }

    private static int pluginId(Context context, String name) {
        try {
            return context.getResources().getIdentifier(name, "id", PLUGIN_PACKAGE);
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private static boolean isDialogExpanded(View volumeView) {
        try {
            Method method = Reflect.findMethodExact(volumeView.getClass(), "isExpanded");
            if (method != null) {
                Object value = method.invoke(volumeView);
                if (value instanceof Boolean) return (Boolean) value;
            }
        } catch (Throwable ignored) {
        }
        return false;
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
        // Never hardcode a plugin resource id: look it up by name for this plugin build.
        int id = pluginId(volumeView.getContext(), "miui_volume_ringer_layout");
        if (id != 0) {
            View found = volumeView.findViewById(id);
            if (found instanceof ViewGroup) return (ViewGroup) found;
        }
        return null;
    }
}