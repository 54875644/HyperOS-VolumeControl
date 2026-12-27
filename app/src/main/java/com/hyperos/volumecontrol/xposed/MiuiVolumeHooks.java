package com.hyperos.volumecontrol.xposed;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import com.hyperos.volumecontrol.shared.VolumeState;
import com.hyperos.volumecontrol.xposed.ui.LockToggleView;
import com.hyperos.volumecontrol.xposed.ui.LockUi;
import com.hyperos.volumecontrol.xposed.ui.Ui;

import java.lang.reflect.Method;
import java.util.Map;
import java.util.WeakHashMap;

import io.github.libxposed.api.XposedInterface.Chain;
import io.github.libxposed.api.XposedInterface.ExceptionMode;
import io.github.libxposed.api.XposedInterface.Hooker;
import io.github.libxposed.api.XposedModule;

/**
 * Hooks the real HyperOS volume panel, which is loaded as {@code miui.systemui.plugin} inside
 * SystemUI. The classes are not part of the SystemUI APK's main classloader, so they have to be
 * found through the plugin injector or by watching ClassLoader calls.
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

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Object LOCK = new Object();
    private static final Map<View, LockToggleView> LOCKS = new WeakHashMap<>();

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
            // The map is normally a private static field; read it reflectively.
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
            hook(viewClass, showView, new Hooker() {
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
            hook(viewClass, notifyAccessibility, new Hooker() {
                @Override
                public Object intercept(Chain chain) throws Throwable {
                    Object result = chain.proceed();
                    Object view = chain.getThisObject();
                    MAIN.post(() -> attachToView(view));
                    return result;
                }
            });
        }

        Method expand = Reflect.findMethodExact(controllerClass, "onExpandClicked");
        if (expand != null) {
            hook(controllerClass, expand, new Hooker() {
                @Override
                public Object intercept(Chain chain) throws Throwable {
                    Object controller = chain.getThisObject();
                    try {
                        VolumeState state = StateClient.get();
                        Context context = contextOf(controller);
                        if (context != null) {
                            VolumeState fresh = StateClient.fetchNow(context);
                            if (fresh != null) state = fresh;
                        }
                        if (state.enabled && isNormalVolumePanel(controller)) {
                            if (context != null) {
                                VolumePanelHost.show(context, windowTypeOf(controller));
                                invokeInt(controller, "dismissH", 1);
                                return null;
                            }
                        }
                    } catch (Throwable t) {
                        warn("Unable to open replacement panel, falling back to stock", t);
                    }
                    return chain.proceed();
                }
            });
        } else {
            warn("VolumePanelViewController.onExpandClicked() not found");
        }

        Method showController = Reflect.findMethodExact(controllerClass, "showH", int.class);
        if (showController != null) {
            hook(controllerClass, showController, new Hooker() {
                @Override
                public Object intercept(Chain chain) throws Throwable {
                    Object result = chain.proceed();
                    NativeVolumeLock.setController(chain.getThisObject());
                    LockUi.refreshAll();
                    return result;
                }
            });
        }

        Method updateColumn = Reflect.findMethodExact(
                controllerClass, "updateVolumeColumnH", columnClass);
        if (updateColumn != null) {
            hook(controllerClass, updateColumn, new Hooker() {
                @Override
                public Object intercept(Chain chain) throws Throwable {
                    Object result = chain.proceed();
                    try {
                        NativeVolumeLock.applyColumn(chain.getArg(0));
                    } catch (Throwable ignored) {
                    }
                    return result;
                }
            });
        }
    }

    private static void hook(Class<?> cls, Method method, Hooker hooker) {
        XposedModule module = sModule;
        if (module == null) return;
        try {
            module.hook(method).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(hooker);
        } catch (Throwable t) {
            warn("Hook failed: " + cls.getName() + "." + method.getName(), t);
        }
    }

    private static void warn(String message) {
        XposedModule module = sModule;
        if (module != null) module.log(Log.WARN, TAG, message);
    }

    private static void warn(String message, Throwable t) {
        XposedModule module = sModule;
        if (module != null) module.log(Log.WARN, TAG, message, t);
    }

    private static boolean isNormalVolumePanel(Object controller) {
        Object view = Reflect.getField(controller, "mVolumeView");
        if (view == null) return true;
        return isNormalVolumePanelView(view);
    }

    private static boolean isNormalVolumePanelView(Object view) {
        Object cc = Reflect.getField(view, "isControlCenterPanel");
        if (Boolean.TRUE.equals(cc)) return false;
        Object needDialog = Reflect.getField(view, "mNeedShowDialog");
        return !Boolean.FALSE.equals(needDialog);
    }

    private static Context contextOf(Object controller) {
        Object context = Reflect.getField(controller, "mContext");
        if (context instanceof Context) return (Context) context;
        context = Reflect.getField(controller, "mSystemUIContext");
        if (context instanceof Context) return (Context) context;
        Object view = Reflect.getField(controller, "mVolumeView");
        if (view instanceof View) return ((View) view).getContext();
        return null;
    }

    private static int windowTypeOf(Object controller) {
        Object dialogController = Reflect.getField(controller, "mVolumePanelDialogController");
        Object window = Reflect.getField(dialogController, "mWindow");
        if (window instanceof android.view.Window) {
            return ((android.view.Window) window).getAttributes().type;
        }
        return 2010; // WindowManager.LayoutParams.TYPE_VOLUME_OVERLAY, hidden from the SDK.
    }

    private static void invokeInt(Object target, String name, int value) {
        try {
            Method method = Reflect.findMethodExact(target.getClass(), name, int.class);
            if (method != null) method.invoke(target, value);
        } catch (Throwable ignored) {
        }
    }

    private static void attachToView(Object viewObject) {
        if (!(viewObject instanceof View)) return;
        View view = (View) viewObject;
        if (!isNormalVolumePanelView(view)) return;
        View expand = expandButton(view);
        if (expand == null) return;
        try {
            ensureExpandClick(view, expand);
            installLockButton(expand);
            LockUi.init();
        } catch (Throwable t) {
            warn("Unable to attach lock button to MIUI volume panel", t);
        }
    }

    private static View expandButton(View view) {
        try {
            Method method = Reflect.findMethodExact(view.getClass(), "getExpandButton");
            if (method == null) return null;
            Object result = method.invoke(view);
            return result instanceof View ? (View) result : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void ensureExpandClick(View volumeView, View expand) {
        if (expand == null) return;
        expand.setClickable(true);
        expand.setOnClickListener(v -> {
            // Let the controller's hook decide whether to show our panel or the stock expanded
            // panel. This also keeps the three-dot usable when accessibility mode is off.
            Object callback = Reflect.getField(volumeView, "mCallback");
            if (callback == null) return;
            try {
                Method onExpand = Reflect.findMethodExact(callback.getClass(), "onExpandClicked");
                if (onExpand != null) onExpand.invoke(callback);
            } catch (Throwable t) {
                warn("Unable to invoke volume panel expand callback", t);
            }
        });
    }

    private static void installLockButton(View expand) {
        Object parentObject = expand.getParent();
        if (!(parentObject instanceof ViewGroup)) return;
        ViewGroup parent = (ViewGroup) parentObject;
        synchronized (LOCKS) {
            LockToggleView existing = LOCKS.get(parent);
            if (existing != null && existing.getParent() != parent) {
                LOCKS.remove(parent);
                existing = null;
            }
            if (existing == null) {
                existing = new LockToggleView(expand.getContext());
                existing.setOnClickListener(v -> LockUi.toggleLock(v.getContext()));
                int size = 0;
                try {
                    size = expand.getWidth();
                } catch (Throwable ignored) {
                }
                if (size <= 0) size = Ui.dp(expand.getContext(), 40f);
                int buttonHeight = expand.getHeight() > 0 ? expand.getHeight() : size;
                ViewGroup.LayoutParams old = expand.getLayoutParams();
                if (parent instanceof FrameLayout) {
                    FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(size, size);
                    if (old instanceof FrameLayout.LayoutParams) {
                        FrameLayout.LayoutParams flp = (FrameLayout.LayoutParams) old;
                        lp.gravity = flp.gravity;
                        lp.leftMargin = flp.leftMargin;
                        lp.rightMargin = flp.rightMargin;
                        lp.bottomMargin = flp.bottomMargin;
                        lp.topMargin = flp.topMargin + buttonHeight + Ui.dp(
                                expand.getContext(), 6f);
                    } else {
                        lp.gravity = Gravity.TOP | Gravity.END;
                        lp.topMargin = size + Ui.dp(expand.getContext(), 6f);
                    }
                    parent.addView(existing, lp);
                } else {
                    ViewGroup.MarginLayoutParams lp = old instanceof ViewGroup.MarginLayoutParams
                            ? new ViewGroup.MarginLayoutParams(old)
                            : new ViewGroup.MarginLayoutParams(size, size);
                    if (lp.width <= 0) lp.width = size;
                    if (lp.height <= 0) lp.height = size;
                    parent.addView(existing, lp);
                }
                LOCKS.put(parent, existing);
            }
            LockUi.register(existing);
        }
    }
}
