package com.hyperos.volumecontrol.xposed;

import android.content.Context;
import android.content.res.Resources;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.media.AudioPlaybackConfiguration;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import com.hyperos.volumecontrol.xposed.ui.AudioApps;
import com.hyperos.volumecontrol.xposed.ui.Ui;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;

/**
 * Adds one extra volume column for the app that is currently playing, right behind the native
 * media column, and moves every other playing app to swipeable extra pages.
 *
 * <p>Only additions: the stock columns, their order, the panel size and the native expand
 * animation are left untouched. When the module is off, or nothing is playing, the stock four
 * columns stay exactly as they are.</p>
 */
public final class AppVolumeColumns {
    private static final String TAG = "VolumeControl/Apps";
    private static final String PLUGIN = "miui.systemui.plugin";
    private static final String COLUMN_CLASS = "com.android.systemui.miui.volume.VolumeColumn";
    private static final int PAGE_SIZE = 5;
    private static final int APP_STREAM_BASE = 1000;
    private static final float COLUMN_WIDTH_DP = 48f;
    private static final float COLUMN_HEIGHT_DP = 172f;
    private static final float COLUMN_MARGIN_DP = 3f;
    private static final float COLUMN_GAP_DP = 14f;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final List<View> OWN_VIEWS = new ArrayList<>();
    private static final List<Object> OWN_OBJECTS = new ArrayList<>();
    /** Original root LayoutParams width/height of stock columns, keyed by their root view. */
    private static final java.util.Map<View, int[]> STOCK_ROOT_SIZE =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());
    /** Stock columns that we hid on page 2+, so page 1 can restore exactly those. */
    private static final List<Object> HIDDEN_BY_US = new ArrayList<>();
    private static final Runnable RELOAD_AND_APPLY = () -> {
        reload();
        apply();
    };

    private static volatile Object sController;
    private static volatile Object sLastMediaColumn;
    private static volatile Context sContext;
    private static volatile AudioManager sAudio;
    private static volatile boolean sCallbackRegistered;
    private static volatile boolean sStateListening;
    private static volatile boolean sLastEnabled;
    private static volatile boolean sApplying;
    private static volatile boolean sRestoring;
    private static volatile boolean sNativeStyled;
    private static volatile Class<?> sColumnClass;
    private static View sStrip;
    private static ViewGroup sStripHost;
    private static boolean sContainerForced;
    private static int sSavedContainerWidth = ViewGroup.LayoutParams.MATCH_PARENT;
    private static int sPage;
    private static long sInternalUntil;
    private static List<AudioApps.AppEntry> sApps = new ArrayList<>();
    /**
     * Native expand animation runs for 300 ms (miui_volume_expand_animation_duration). Inserting
     * the extra column while the stock columns are still translating leaves it parked at the final
     * x while the ringer column animates into the same place, so the two visibly overlap until
     * the next native updateColumnH(). Do not touch the column strip during that window.
     */
    private static final long EXPAND_SETTLE_MS = 340L;
    private static volatile long sExpandedAt;

    private static boolean sTouchActive;
    private static boolean sTouchSwiped;
    private static int sPendingDelta;
    private static float sTouchDownX;
    private static float sTouchDownY;
    private static volatile boolean sPageAnimating;

    private AppVolumeColumns() {
    }

    public static void setColumnClass(Class<?> columnClass) {
        if (columnClass != null) sColumnClass = columnClass;
    }

    /** Called when the stock panel window is shown. */
    public static void onPanelShown(Object controller) {
        remember(controller);
        ensureStateListener();
        // The module app writes the switch straight to the provider; refresh when the panel opens
        // so the lock capsule cannot show a state left over from before that toggle.
        StateClient.refreshAsync();
        registerPlaybackCallback();
        sPage = 0;
        if (!isExpanded(controller)) sExpandedAt = 0L;
        cancelPageAnimation(controller == null ? null : expandedContainer(controller));
        MAIN.removeCallbacks(RELOAD_AND_APPLY);
        MAIN.postDelayed(RELOAD_AND_APPLY, 60L);
    }

    /** Called after the native expanded/collapsed transition. */
    public static void onExpandedChanged(Object controller) {
        remember(controller);
        ensureStateListener();
        registerPlaybackCallback();
        boolean expanded = isExpanded(controller);
        long now = SystemClock.uptimeMillis();
        if (expanded && sExpandedAt == 0L) sExpandedAt = now;
        if (!expanded) sExpandedAt = 0L;
        MAIN.removeCallbacks(RELOAD_AND_APPLY);
        long delay = 40L;
        if (expanded) {
            delay = Math.max(40L, EXPAND_SETTLE_MS - (now - sExpandedAt));
        }
        MAIN.postDelayed(AppVolumeColumns::apply, delay);
    }

    /**
     * Called synchronously on the main thread right before the native controller collapses the
     * panel. The native collapse reparents every child of the expanded container into the
     * collapsed one, so our extra columns must be removed first or they flash in the small panel.
     */
    public static void prepareCollapse() {
        if (sApplying) return;
        sApplying = true;
        sExpandedAt = 0L;
        try {
            Object controller = sController;
            ViewGroup container = controller == null ? null : expandedContainer(controller);
            if (container != null) clearOwnViews(container);
            // Put every stock column hidden by an extra page back before the native controller
            // computes the collapsed layout, otherwise its GONE state can survive the collapse.
            restoreHiddenSystemColumns();
            cancelPageAnimation(container);
            restoreContainerWidth(container);
            removeStrip();
            restoreNativeIfStyled();
            sPage = 0;
        } catch (Throwable t) {
            warn("prepareCollapse failed", t);
        } finally {
            sApplying = false;
        }
    }

    /**
     * Called right after the native controller ran updateColumnH()/updateVolumeColumnH().
     * updateColumnH() resets every stock column back to its 58 dp size and VISIBLE, so on the
     * main page we re-apply the narrowed widths, and on extra pages we hide them again.
     */
    public static void onColumnUpdated(Object column) {
        if (sRestoring || sApplying) return;
        Object controller = sController;
        if (controller == null) return;
        if (!isExpanded(controller) || !StateClient.get().enabled || sApps.isEmpty()) {
            restoreNativeIfStyled();
            return;
        }
        if (sPage == 0) {
            styleNativeColumns(controller);
        } else {
            List<?> columns = controllerColumns(controller);
            if (columns != null) hideSystemColumns(columns);
        }
    }

    /**
     * Horizontal swipe detection. It is fed from the plugin's own onInterceptTouchEvent hook, so
     * it observes the same gesture the stock vertical sliders get. Vertical drags never switch
     * the page; a mostly-horizontal drag longer than 48 dp does.
     */
    public static void handleTouch(MotionEvent event) {
        if (event == null) return;
        Object controller = sController;
        if (controller == null || !isExpanded(controller) || totalPages() <= 1 || sPageAnimating) {
            sTouchActive = false;
            sPendingDelta = 0;
            return;
        }
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                sTouchActive = true;
                sTouchSwiped = false;
                sPendingDelta = 0;
                sTouchDownX = event.getRawX();
                sTouchDownY = event.getRawY();
                break;
            case MotionEvent.ACTION_MOVE:
                if (!sTouchActive) break;
                float dx = event.getRawX() - sTouchDownX;
                float dy = event.getRawY() - sTouchDownY;
                float threshold = dp(context(), 42f);
                if (Math.abs(dx) >= threshold && Math.abs(dx) > Math.abs(dy) * 1.4f) {
                    // Only remember the direction here. Committing on ACTION_UP keeps the page
                    // from being rebuilt in the middle of the gesture the slider is consuming.
                    sTouchSwiped = true;
                    sPendingDelta = dx < 0 ? 1 : -1;
                }
                break;
            case MotionEvent.ACTION_UP:
                if (sTouchSwiped && sPendingDelta != 0) {
                    final int delta = sPendingDelta;
                    MAIN.post(() -> switchPage(delta));
                }
                sTouchActive = false;
                sTouchSwiped = false;
                sPendingDelta = 0;
                break;
            case MotionEvent.ACTION_CANCEL:
                sTouchActive = false;
                sTouchSwiped = false;
                sPendingDelta = 0;
                break;
            default:
                break;
        }
    }

    private static void remember(Object controller) {
        if (controller != null) sController = controller;
    }

    /** React immediately when the module's master switch is turned off/on while expanded. */
    private static void ensureStateListener() {
        if (sStateListening) return;
        sStateListening = true;
        sLastEnabled = StateClient.get().enabled;
        StateClient.addListener(state -> {
            boolean enabled = state != null && state.enabled;
            if (enabled == sLastEnabled) return;
            sLastEnabled = enabled;
            MAIN.post(AppVolumeColumns::apply);
        });
    }

    private static void registerPlaybackCallback() {
        if (sCallbackRegistered) return;
        Context context = context();
        AudioManager am = audioManager();
        if (context == null || am == null) return;
        try {
            am.registerAudioPlaybackCallback(new AudioManager.AudioPlaybackCallback() {
                @Override
                public void onPlaybackConfigChanged(List<AudioPlaybackConfiguration> configs) {
                    if (System.currentTimeMillis() < sInternalUntil) return;
                    MAIN.removeCallbacks(RELOAD_AND_APPLY);
                    MAIN.postDelayed(RELOAD_AND_APPLY, 160L);
                }
            }, MAIN);
            sCallbackRegistered = true;
        } catch (Throwable t) {
            warn("registerAudioPlaybackCallback failed", t);
        }
    }

    private static void reload() {
        Context context = context();
        AudioManager am = audioManager();
        if (context == null || am == null) return;
        try {
            List<AudioPlaybackConfiguration> configs = am.getActivePlaybackConfigurations();
            sApps = AudioApps.load(context, configs);
            log("playing apps: " + sApps.size());
        } catch (Throwable t) {
            sApps = new ArrayList<>();
            warn("loading playback configs failed", t);
        }
        int pages = totalPages();
        if (sPage >= pages) sPage = Math.max(0, pages - 1);
    }

    private static int totalPages() {
        if (sApps.isEmpty()) return 1;
        int rest = sApps.size() - 1;
        return 1 + (rest + PAGE_SIZE - 1) / PAGE_SIZE;
    }

    /** Re-applies the current page. Safe to call repeatedly. */
    public static void apply() {
        if (sApplying) return;
        Object controller = sController;
        if (controller != null && isExpanded(controller) && sExpandedAt != 0L) {
            long wait = EXPAND_SETTLE_MS - (SystemClock.uptimeMillis() - sExpandedAt);
            if (wait > 0L) {
                MAIN.removeCallbacks(RELOAD_AND_APPLY);
                MAIN.postDelayed(RELOAD_AND_APPLY, wait);
                return;
            }
        }
        sApplying = true;
        try {
            applyInternal();
        } catch (Throwable t) {
            warn("apply failed", t);
        } finally {
            sApplying = false;
        }
    }

    private static void applyInternal() {
        Object controller = sController;
        if (controller == null) return;
        Context context = context();
        ViewGroup container = expandedContainer(controller);
        boolean expanded = isExpanded(controller);
        if (!expanded || context == null || container == null || !StateClient.get().enabled) {
            detach();
            return;
        }

        // Reload every time the page is (re)built so stopped apps disappear and newly started
        // apps get their own column.
        reload();
        int pages = totalPages();
        if (sPage < 0 || sPage >= pages) sPage = 0;

        List<Object> nativeColumns = new ArrayList<>();
        Object mediaColumn = null;
        List<?> columns = controllerColumns(controller);
        if (columns != null) {
            for (Object column : columns) {
                if (column == null) continue;
                nativeColumns.add(column);
                if (mediaColumn == null && NativeVolumeLock.isMediaColumn(column)) {
                    mediaColumn = column;
                }
            }
        }
        sLastMediaColumn = mediaColumn;
        View mediaView = mediaColumn == null ? null : columnView(mediaColumn);
        View mediaHost = mediaView == null ? null : hostIn(container, mediaView);
        log("expand: native=" + nativeColumns.size() + " media=" + (mediaView != null)
                + " apps=" + sApps.size() + " pages=" + pages + " page=" + sPage);

        clearOwnViews(container);

        if (sApps.isEmpty()) {
            restoreContainerWidth(container);
            restoreHiddenSystemColumns();
            removeStrip();
            restoreNativeIfStyled();
            return;
        }
        // Keep the column strip at the stock 274 dp expanded content width on every page;
        // otherwise page 2 with only one 48 dp app column would right-align inside the panel.
        forceContainerWidth(container, context);

        if (sPage == 0) {
            restoreHiddenSystemColumns();
            styleNativeColumns(controller);
            if (mediaHost != null && mediaHost.getParent() == container) {
                if (!addAppColumn(container, mediaHost, sApps.get(0), 0)) {
                    log("app column could not be added; keeping native columns");
                }
            } else {
                warn("media host view not found; app column skipped", null);
            }
        } else {
            hideSystemColumns(nativeColumns);
            int base = 1 + (sPage - 1) * PAGE_SIZE;
            for (int i = 0; i < PAGE_SIZE; i++) {
                int index = base + i;
                if (index >= sApps.size()) break;
                addAppColumn(container, null, sApps.get(index), i);
            }
        }

        updateStrip(container, context, pages);
        settleLayout(container);
    }

    /**
     * Adding a child to the fixed-width column strip normally requests a layout, but during the
     * panel's own transitions that request can be dropped. A hardware volume key later runs the
     * native updateColumnH(), which is why the overlap disappeared only after pressing a key.
     * Ask for a layout explicitly, again on the next frame, and log the geometry if the app and
     * ringer columns still share a left edge.
     */
    private static void settleLayout(ViewGroup container) {
        if (container == null) return;
        container.requestLayout();
        android.view.ViewParent parent = container.getParent();
        if (parent instanceof View) ((View) parent).requestLayout();
        MAIN.post(() -> {
            container.requestLayout();
            container.invalidate();
        });
        MAIN.postDelayed(() -> logGeometry(container), 48L);
    }

    private static void logGeometry(ViewGroup container) {
        Object controller = sController;
        if (controller == null) return;
        View ringer = null;
        List<?> columns = controllerColumns(controller);
        if (columns != null) {
            for (Object column : columns) {
                Object stream = invokeNoArg(column, "getStream");
                if (stream instanceof Integer && (Integer) stream == AudioManager.STREAM_RING) {
                    ringer = columnView(column);
                    break;
                }
            }
        }
        if (ringer == null) return;
        synchronized (OWN_VIEWS) {
            for (View child : new ArrayList<>(OWN_VIEWS)) {
                if (child.getParent() != container || child.getWidth() <= 0) continue;
                if (child.getLeft() == ringer.getLeft()) {
                    log("geometry overlap app=" + child.getLeft() + ".." + child.getRight()
                            + " ringer=" + ringer.getLeft() + ".." + ringer.getRight()
                            + " appW=" + child.getWidth()
                            + " ringerW=" + ringer.getWidth()
                            + " children=" + container.getChildCount());
                    forceNativeColumnUpdate();
                }
            }
        }
    }

    /** Runs the same native pass a hardware volume key would, then lets our hook restyle. */
    private static void forceNativeColumnUpdate() {
        Object column = sLastMediaColumn;
        Object controller = sController;
        Class<?> columnClass = sColumnClass;
        if (column == null || controller == null || columnClass == null) return;
        try {
            Method update = Reflect.findMethodExact(controller.getClass(), "updateColumnH",
                    columnClass);
            if (update == null) return;
            update.setAccessible(true);
            update.invoke(controller, column);
            log("geometry fallback: native updateColumnH reflow");
        } catch (Throwable t) {
            warn("geometry fallback updateColumnH failed", t);
        }
    }

    /** Restores the stock panel to its untouched state. */
    private static void detach() {
        sExpandedAt = 0L;
        Object controller = sController;
        ViewGroup container = controller == null ? null : expandedContainer(controller);
        if (container != null) clearOwnViews(container);
        cancelPageAnimation(container);
        restoreContainerWidth(container);
        removeStrip();
        if (controller != null) {
            List<?> columns = controllerColumns(controller);
            // Only the expanded container is ours to restore: in the collapsed panel the stock
            // controller deliberately keeps just the active column visible (others are GONE),
            // so touching visibility there would stack all four columns in the small panel.
            if (columns != null && isExpanded(controller)) {
                restoreHiddenSystemColumns();
            } else {
                HIDDEN_BY_US.clear();
            }
        }
        restoreNativeIfStyled();
        sPage = 0;
    }

    // ---------------------------------------------------------------- native restore

    /**
     * Re-runs the stock controller's updateColumnH() once, which puts every stock column back
     * to the width, margins, visibility and icon tint the native code computed for the current
     * expanded state.
     */
    private static void restoreNativeIfStyled() {
        if (!sNativeStyled) return;
        Object controller = sController;
        if (controller == null) {
            sNativeStyled = false;
            return;
        }
        sRestoring = true;
        List<?> columns = null;
        try {
            // The stock updateColumnH() resets margins and inner slider sizes, but it never
            // touches the column root's LayoutParams (its width stays whatever we set). Put
            // the original wrap_content width/height back first so the stock measure is exact.
            restoreStockRootSizes();
            columns = controllerColumns(controller);
            if (columns != null && !columns.isEmpty()) {
                Object first = columns.get(0);
                Class<?> param = sColumnClass != null ? sColumnClass : first.getClass();
                Method update = Reflect.findMethodExact(controller.getClass(), "updateColumnH", param);
                if (update != null) {
                    update.setAccessible(true);
                    update.invoke(controller, first);
                } else {
                    fallbackRestoreNative(controller, columns);
                }
            }
        } catch (Throwable t) {
            warn("restoring native column sizes failed", t);
            try {
                if (columns != null) fallbackRestoreNative(controller, columns);
            } catch (Throwable ignored) {
            }
        } finally {
            sRestoring = false;
            sNativeStyled = false;
        }
    }

    private static void restoreStockRootSizes() {
        synchronized (STOCK_ROOT_SIZE) {
            for (java.util.Map.Entry<View, int[]> e : new ArrayList<>(STOCK_ROOT_SIZE.entrySet())) {
                View root = e.getKey();
                int[] size = e.getValue();
                if (root == null || size == null) continue;
                ViewGroup.LayoutParams lp = root.getLayoutParams();
                if (lp != null) {
                    lp.width = size[0];
                    lp.height = size[1];
                    root.setLayoutParams(lp);
                }
            }
            STOCK_ROOT_SIZE.clear();
        }
    }

    /** Manual fallback used only when updateColumnH cannot be invoked. */
    private static void fallbackRestoreNative(Object controller, List<?> columns) {
        boolean expanded = isExpanded(controller);
        for (Object column : columns) {
            View root = columnView(column);
            if (root == null) continue;
            ViewGroup.LayoutParams lp = root.getLayoutParams();
            if (lp == null) continue;
            lp.width = ViewGroup.LayoutParams.WRAP_CONTENT;
            if (expanded && lp instanceof ViewGroup.MarginLayoutParams) {
                ViewGroup.MarginLayoutParams m = (ViewGroup.MarginLayoutParams) lp;
                Object stream = invokeNoArg(column, "getStream");
                boolean last = stream instanceof Integer
                        && (Integer) stream == AudioManager.STREAM_NOTIFICATION;
                m.leftMargin = 0;
                m.rightMargin = last ? 0 : dp(root.getContext(), COLUMN_GAP_DP);
            }
            root.setLayoutParams(lp);
            if (!expanded) continue;
            int w = dp(root.getContext(), 58f);
            int h = dp(root.getContext(), COLUMN_HEIGHT_DP);
            for (String name : new String[]{"slider", "progressViewBg", "progressView"}) {
                Object child = Reflect.getField(column, name);
                if (!(child instanceof View)) continue;
                View v = (View) child;
                ViewGroup.LayoutParams clp = v.getLayoutParams();
                if (clp == null) continue;
                clp.width = w;
                clp.height = h;
                v.setLayoutParams(clp);
            }
        }
    }

    // ---------------------------------------------------------------- columns

    private static void clearOwnViews(ViewGroup container) {
        for (View view : new ArrayList<>(OWN_VIEWS)) {
            if (view.getParent() == container) container.removeView(view);
            else if (view.getParent() instanceof ViewGroup) {
                ((ViewGroup) view.getParent()).removeView(view);
            }
        }
        OWN_VIEWS.clear();
        OWN_OBJECTS.clear();
    }

    /** Builds one application column and inserts it behind {@code afterView}. */
    private static boolean addAppColumn(ViewGroup container, View afterView,
                                        AudioApps.AppEntry entry, int slot) {
        View host = null;
        Object pluginColumn = null;
        try {
            pluginColumn = newNativeColumn(container, slot);
        } catch (Throwable t) {
            warn("native VolumeColumn failed for " + entry.pkg, t);
        }
        if (pluginColumn != null) {
            View view = columnView(pluginColumn);
            if (view != null) {
                if (view.getParent() instanceof ViewGroup) {
                    ((ViewGroup) view.getParent()).removeView(view);
                }
                // Insert once at the final index. Adding and then removing the column to reorder
                // it detaches its MiuiVolumeSeekBar, which calls resetView() with an anim
                // listener that is only installed by the native expanded path.
                int index = insertIndex(container, afterView, slot);
                container.addView(view, Math.min(index, container.getChildCount()), defaultParams());
                host = hostIn(container, view);
                if (host == null) host = view;
                if (host.getParent() == container) wire(pluginColumn, entry);
            }
        }
        if (host == null || host.getParent() != container) {
            View fallback = inflateColumn(container, entry);
            if (fallback != null) {
                int index = insertIndex(container, afterView, slot);
                container.addView(fallback, Math.min(index, container.getChildCount()),
                        defaultParams());
                host = fallback;
                pluginColumn = null;
                installFallbackAnimListener(fallback);
            }
        }
        if (host == null) {
            log("no way to build an app column for " + entry.pkg);
            return false;
        }
        if (host.getParent() == null) container.addView(host, defaultParams());

        ViewGroup.LayoutParams lp = host.getLayoutParams();
        if (lp == null) lp = defaultParams();
        int width = dp(container.getContext(), COLUMN_WIDTH_DP);
        int margin = dp(container.getContext(), COLUMN_MARGIN_DP);
        lp.width = width;
        if (lp instanceof ViewGroup.MarginLayoutParams) {
            ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) lp;
            mlp.leftMargin = margin;
            mlp.rightMargin = margin;
        }
        host.setLayoutParams(lp);

        if (pluginColumn != null) {
            shrinkNativeColumn(pluginColumn);
            OWN_OBJECTS.add(pluginColumn);
        } else {
            shrinkFallbackColumn(host);
        }
        OWN_VIEWS.add(host);
        log("app column added: " + entry.pkg + " native=" + (pluginColumn != null));
        return true;
    }

    /** Final child index for a new column, computed before it is attached. */
    private static int insertIndex(ViewGroup container, View afterView, int slot) {
        if (afterView != null && afterView.getParent() == container) {
            return container.indexOfChild(afterView) + 1 + slot;
        }
        return container.getChildCount();
    }

    private static ViewGroup.LayoutParams defaultParams() {
        return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT);
    }

    /** Top-most view under {@code container} that contains {@code view}. */
    private static View hostIn(ViewGroup container, View view) {
        View current = view;
        for (int i = 0; i < 6 && current != null; i++) {
            Object parent = current.getParent();
            if (parent == container) return current;
            current = parent instanceof View ? (View) parent : null;
        }
        return null;
    }

    /** Tries the plugin's own {@code VolumeColumn}, which carries the stock look. */
    private static Object newNativeColumn(ViewGroup container, int slot) throws Exception {
        Class<?> columnClass = sColumnClass;
        if (columnClass == null) {
            // LinearLayout / View are boot classes: their getClassLoader() is null. The
            // VolumeColumn class must be loaded through the plugin controller's class loader.
            Object controller = sController;
            ClassLoader cl = controller != null
                    ? controller.getClass().getClassLoader()
                    : AppVolumeColumns.class.getClassLoader();
            columnClass = Reflect.loadClass(cl, COLUMN_CLASS);
            if (columnClass == null) {
                warn("VolumeColumn class not loadable with plugin classloader", null);
                return null;
            }
            sColumnClass = columnClass;
        }
        Object column = columnClass.getDeclaredConstructor().newInstance();
        Method init = null;
        for (Method candidate : columnClass.getDeclaredMethods()) {
            if ("initColumn".equals(candidate.getName()) && candidate.getParameterCount() == 6) {
                init = candidate;
                break;
            }
        }
        if (init == null) {
            warn("VolumeColumn.initColumn(Context,ViewGroup,int,boolean,boolean,boolean) not found", null);
            return null;
        }
        init.setAccessible(true);
        Class<?>[] types = init.getParameterTypes();
        Object[] args = new Object[6];
        // z2=important, z3=isNeedShowDialog, z4=expanded. Never pass expanded=true here:
        // setExpanded() runs before the layout is inflated and touches the not-yet-created icon.
        boolean[] booleanArgs = {true, true, false};
        int booleanIndex = 0;
        Context ctx = context();
        if (ctx == null) ctx = container.getContext();
        for (int i = 0; i < 6; i++) {
            Class<?> type = types[i];
            if (type == int.class || type == Integer.class) {
                args[i] = APP_STREAM_BASE + slot;
            } else if (type == boolean.class || type == Boolean.class) {
                args[i] = booleanIndex < booleanArgs.length ? booleanArgs[booleanIndex++] : Boolean.FALSE;
            } else if (Context.class.isAssignableFrom(type)) {
                args[i] = ctx;
            } else if (ViewGroup.class.isAssignableFrom(type)) {
                args[i] = container;
            } else {
                return null;
            }
        }
        init.invoke(column, args);
        // Now the view, seekbar and icon exist, so it is safe to switch the column to its
        // expanded look and apply the native expanded 4-stream sizing.
        invokeBoolean(column, "setExpanded", true);
        invokeBoolean(column, "setSliderResource", true);
        invokeBoolean(column, "setSliderTintColorList", true);
        Method setSize = Reflect.findMethodExact(columnClass, "setSize", boolean.class, boolean.class);
        if (setSize != null) {
            setSize.setAccessible(true);
            setSize.invoke(column, Boolean.TRUE, Boolean.TRUE);
        }
        // The stock controller installs MiuiVolumeSeekBar's SlideContainerAnim listener in
        // initAnimListener(VolumeColumn). Columns created here bypass that path, and a seekbar
        // with a null listener crashes SystemUI in resetView()/updateViewHeight() the moment
        // the column is detached or dragged. Wire the exact same native listener now, before
        // the view is attached for the first time.
        attachAnimListener(column);
        return column;
    }

    /**
     * Binds the native seekbar anim listener through {@code VolumePanelViewController
     * .initAnimListener(VolumeColumn)}; falls back to a minimal listener so a missing native
     * method can never leave {@code mSeekBarAnimListener == null}.
     */
    private static void attachAnimListener(Object column) {
        Object controller = sController;
        if (controller != null) {
            try {
                Class<?> param = sColumnClass != null ? sColumnClass : column.getClass();
                Method init = Reflect.findMethodExact(controller.getClass(), "initAnimListener", param);
                if (init == null && param != column.getClass()) {
                    init = Reflect.findMethodExact(controller.getClass(), "initAnimListener",
                            column.getClass());
                }
                if (init != null) {
                    init.setAccessible(true);
                    init.invoke(controller, column);
                    log("seekbar anim listener bound via native initAnimListener");
                    return;
                }
            } catch (Throwable t) {
                warn("native initAnimListener failed; installing minimal seekbar anim listener", t);
            }
        }
        View view = columnView(column);
        if (view != null) installFallbackAnimListener(view);
    }

    /**
     * Minimal implementation of {@code MiuiVolumeSeekBar$SeekBarAnimListener}. It only keeps
     * resetView() safe; the stock seekbar drag animation is intentionally a no-op here.
     */
    private static void installFallbackAnimListener(View root) {
        View bar = findSeekBar(root);
        if (bar == null) return;
        try {
            ClassLoader cl = bar.getClass().getClassLoader();
            if (cl == null) return;
            Class<?> iface = Reflect.loadClass(
                    cl, "com.android.systemui.miui.volume.MiuiVolumeSeekBar$SeekBarAnimListener");
            if (iface == null || !iface.isInterface()) return;
            InvocationHandler handler = (proxy, method, args) -> {
                String name = method.getName();
                if (method.getDeclaringClass() == Object.class) {
                    if ("equals".equals(name)) return proxy == (args == null ? null : args[0]);
                    if ("hashCode".equals(name)) return System.identityHashCode(proxy);
                    if ("toString".equals(name)) return "VolumeSeekBarAnimListener";
                    return null;
                }
                if ("getHeightArray".equals(name)) return new int[]{0, 0, 0, 0};
                if ("resetView".equals(name)) {
                    root.setScaleX(1f);
                    root.setScaleY(1f);
                    root.setTranslationY(0f);
                }
                return null;
            };
            Object listener = Proxy.newProxyInstance(cl, new Class<?>[]{iface}, handler);
            for (Method m : bar.getClass().getMethods()) {
                if (!"setSeekBarAnimListener".equals(m.getName()) || m.getParameterCount() != 1) {
                    continue;
                }
                m.setAccessible(true);
                m.invoke(bar, listener);
                log("seekbar anim listener bound via fallback proxy");
                return;
            }
        } catch (Throwable t) {
            warn("could not install fallback seekbar anim listener", t);
        }
    }

    private static boolean invokeBoolean(Object target, String name, boolean value) {
        try {
            Method m = Reflect.findMethodExact(target.getClass(), name, boolean.class);
            if (m == null) return false;
            m.setAccessible(true);
            m.invoke(target, value);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** Fallback: inflate the stock column layout so the look still matches. */
    private static View inflateColumn(ViewGroup container, AudioApps.AppEntry entry) {
        Context context = container.getContext();
        try {
            Resources res = context.getResources();
            int layoutId = res.getIdentifier("miui_volume_dialog_column", "layout", PLUGIN);
            if (layoutId == 0) {
                log("plugin column layout not found");
                return null;
            }
            View column = LayoutInflater.from(context).inflate(layoutId, container, false);
            int iconId = res.getIdentifier("volume_column_icon", "id", PLUGIN);
            ImageView icon = iconId == 0 ? null : column.findViewById(iconId);
            if (icon == null) icon = findChild(column, ImageView.class);
            if (icon != null) {
                if (entry.icon != null) icon.setImageDrawable(entry.icon);
                icon.setImageTintList(null);
                icon.setContentDescription(entry.label);
            }
            View bar = findSeekBar(column);
            if (bar instanceof SeekBar) {
                wireSlider((SeekBar) bar, column, entry);
            } else {
                log("app column has no seekbar: " + entry.pkg);
            }
            return column;
        } catch (Throwable t) {
            warn("inflating plugin column failed", t);
            return null;
        }
    }

    private static void wire(Object column, AudioApps.AppEntry entry) {
        Object iconObject = Reflect.getField(column, "icon");
        if (!(iconObject instanceof ImageView)) iconObject = Reflect.getField(column, "mIcon");
        if (iconObject instanceof ImageView) {
            final ImageView icon = (ImageView) iconObject;
            if (entry.icon != null) icon.setImageDrawable(entry.icon);
            // The native updateIconColor() uses a 200 ms color transition on this ImageView's
            // tint list. Clear it now and once more after the transition settles so app icons
            // keep their real colors instead of becoming a monochrome silhouette.
            icon.setImageTintList(null);
            icon.setContentDescription(entry.label);
            icon.setVisibility(View.VISIBLE);
            MAIN.postDelayed(() -> {
                try {
                    icon.setImageTintList(null);
                } catch (Throwable ignored) {
                }
            }, 320L);
        }
        Object title = Reflect.getField(column, "title");
        if (title instanceof TextView) ((TextView) title).setText(entry.label);
        View view = columnView(column);
        if (view != null) view.setContentDescription(entry.label);
        Object sliderObject = Reflect.getField(column, "slider");
        if (sliderObject instanceof SeekBar) {
            wireSlider((SeekBar) sliderObject, view, entry);
        }
    }

    private static void wireSlider(SeekBar slider, View root, AudioApps.AppEntry entry) {
        AudioManager am = audioManager();
        float volume = AudioApps.readVolume(am, entry.pkg,
                StateClient.get().appVolumes.get(entry.pkg));
        slider.setOnSeekBarChangeListener(null);
        slider.setMax(1000);
        slider.setProgress(Math.round(volume * 1000f));
        View progress = root == null ? null : findProgressView(root);
        setMaxLevel(progress, 1000);
        syncProgress(progress, slider);
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar bar, int value, boolean fromUser) {
                syncProgress(progress, bar);
                if (!fromUser) return;
                sInternalUntil = System.currentTimeMillis() + 250L;
                AudioApps.writeVolume(audioManager(), entry.configs, value / 1000f);
            }

            @Override
            public void onStartTrackingTouch(SeekBar bar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar bar) {
                StateClient.setAppVolumeAsync(entry.pkg, bar.getProgress() / 1000f);
            }
        });
    }

    private static void setMaxLevel(View progress, int level) {
        if (progress == null) return;
        try {
            Method method = Reflect.findMethodExact(progress.getClass(), "setMaxLevel", int.class);
            if (method != null) method.invoke(progress, level);
        } catch (Throwable ignored) {
        }
    }

    private static void syncProgress(View progress, SeekBar bar) {
        if (progress == null || bar == null) return;
        for (Method method : progress.getClass().getDeclaredMethods()) {
            if (!"toProgressWithAnim".equals(method.getName())) continue;
            Class<?>[] types = method.getParameterTypes();
            if (types.length != 2) continue;
            if (types[0] != boolean.class && types[0] != Boolean.class) continue;
            try {
                method.setAccessible(true);
                method.invoke(progress, Boolean.FALSE, bar);
            } catch (Throwable ignored) {
            }
            return;
        }
    }

    /**
     * Narrows a native column to 48 dp (plus 3 dp side margins) so five columns — four stock
     * columns and our app column — fit the stock 274 dp expanded content width:
     * 5 * (48 + 3 + 3) = 270 dp <= 274 dp.
     */
    private static void styleNativeColumns(Object controller) {
        List<?> columns = controllerColumns(controller);
        if (columns == null) return;
        int styled = 0;
        for (Object column : columns) {
            if (column == null) continue;
            shrinkNativeColumn(column);
            // The ringer column is created with important=true and is shown in every stock
            // expanded panel. It can still be left GONE by a previous extra-page pass or by a
            // missed native update, which made the first expansion show only four columns until
            // a hardware volume key forced another updateColumnH(). Keep it visible explicitly.
            Object stream = invokeNoArg(column, "getStream");
            if (stream instanceof Integer && (Integer) stream == AudioManager.STREAM_RING) {
                View root = columnView(column);
                if (root != null && root.getVisibility() != View.VISIBLE) {
                    root.setVisibility(View.VISIBLE);
                    log("ringer column forced visible on expanded page 0");
                }
            }
            styled++;
        }
        if (styled > 0) sNativeStyled = true;
    }

    private static void shrinkNativeColumn(Object column) {
        View root = columnView(column);
        if (root == null) return;
        Context context = root.getContext();
        int width = dp(context, COLUMN_WIDTH_DP);
        int height = dp(context, COLUMN_HEIGHT_DP);
        int margin = dp(context, COLUMN_MARGIN_DP);
        ViewGroup.LayoutParams lp = root.getLayoutParams();
        if (lp != null) {
            synchronized (STOCK_ROOT_SIZE) {
                if (!STOCK_ROOT_SIZE.containsKey(root)) {
                    STOCK_ROOT_SIZE.put(root, new int[]{lp.width, lp.height});
                }
            }
            lp.width = width;
            if (lp instanceof ViewGroup.MarginLayoutParams) {
                ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) lp;
                mlp.leftMargin = margin;
                mlp.rightMargin = margin;
            }
            root.setLayoutParams(lp);
        }
        // The inner seekbar / progress background / progress fill are vertically oriented and
        // were sized to 58 x 172 dp by native setSize(); they must follow the 48 dp host width
        // or they overflow into the neighbouring column.
        for (String name : new String[]{"slider", "progressViewBg", "progressView"}) {
            Object child = Reflect.getField(column, name);
            if (!(child instanceof View)) continue;
            View view = (View) child;
            ViewGroup.LayoutParams clp = view.getLayoutParams();
            if (clp == null) continue;
            clp.width = width;
            clp.height = height;
            view.setLayoutParams(clp);
        }
    }

    private static void shrinkFallbackColumn(View root) {
        if (root == null) return;
        int width = dp(root.getContext(), COLUMN_WIDTH_DP);
        int height = dp(root.getContext(), COLUMN_HEIGHT_DP);
        View bar = findSeekBar(root);
        if (bar != null) {
            ViewGroup.LayoutParams lp = bar.getLayoutParams();
            if (lp != null) {
                lp.width = width;
                lp.height = height;
                bar.setLayoutParams(lp);
            }
        }
        View progress = findProgressView(root);
        if (progress != null) {
            Object parent = progress.getParent();
            if (parent instanceof View && parent.getClass().getName().contains("RoundRect")) {
                View bg = (View) parent;
                ViewGroup.LayoutParams blp = bg.getLayoutParams();
                if (blp != null) {
                    blp.width = width;
                    blp.height = height;
                    bg.setLayoutParams(blp);
                }
            }
            ViewGroup.LayoutParams plp = progress.getLayoutParams();
            if (plp != null) {
                plp.width = width;
                plp.height = height;
                progress.setLayoutParams(plp);
            }
        }
    }

    private static void forceContainerWidth(ViewGroup container, Context context) {
        if (container == null) return;
        ViewGroup.LayoutParams lp = container.getLayoutParams();
        if (lp == null) return;
        if (!sContainerForced) {
            sSavedContainerWidth = lp.width;
            sContainerForced = true;
        }
        int width = expandedContentWidth(context);
        if (lp.width != width) {
            lp.width = width;
            container.setLayoutParams(lp);
        }
    }

    private static void restoreContainerWidth(ViewGroup container) {
        if (!sContainerForced) return;
        sContainerForced = false;
        if (container == null) return;
        ViewGroup.LayoutParams lp = container.getLayoutParams();
        if (lp != null && lp.width != sSavedContainerWidth) {
            lp.width = sSavedContainerWidth;
            container.setLayoutParams(lp);
        }
    }

    private static int expandedContentWidth(Context context) {
        try {
            int id = context.getResources().getIdentifier(
                    "miui_volume_content_width_expanded_4stream", "dimen", PLUGIN);
            if (id != 0) return context.getResources().getDimensionPixelSize(id);
        } catch (Throwable ignored) {
        }
        return dp(context, 274f);
    }

    /**
     * Hides the stock columns for page 2+, remembering only the ones that were actually visible
     * so non-expanded streams (stream 10 / >=100 / notification when single) stay GONE.
     */
    private static void hideSystemColumns(List<?> columns) {
        synchronized (HIDDEN_BY_US) {
            for (Object column : columns) {
                View view = columnView(column);
                if (view == null) continue;
                if (view.getVisibility() != View.GONE && !HIDDEN_BY_US.contains(column)) {
                    HIDDEN_BY_US.add(column);
                }
                view.setVisibility(View.GONE);
            }
        }
    }

    private static void restoreHiddenSystemColumns() {
        synchronized (HIDDEN_BY_US) {
            for (Object column : HIDDEN_BY_US) {
                View view = columnView(column);
                if (view != null) view.setVisibility(View.VISIBLE);
            }
            HIDDEN_BY_US.clear();
        }
    }

    // ------------------------------------------------------------------ strip

    private static void updateStrip(ViewGroup container, Context context, int pages) {
        if (pages <= 1) {
            removeStrip();
            return;
        }
        ViewGroup host = stripHost(container);
        if (host == null) return;
        boolean rebuild = sStrip == null || sStripHost != host;
        if (!rebuild && sStrip instanceof ViewGroup) {
            rebuild = ((ViewGroup) sStrip).getChildCount() != pages;
        }
        if (rebuild) {
            removeStrip();
            sStrip = buildStrip(context, pages);
            sStripHost = host;
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(context, 12f),
                    Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            lp.bottomMargin = 0;
            host.addView(sStrip, lp);
        }
        updateDots();
    }

    private static ViewGroup stripHost(ViewGroup container) {
        Object parent = container.getParent();
        while (parent instanceof View) {
            if (parent instanceof FrameLayout) return (FrameLayout) parent;
            parent = ((View) parent).getParent();
        }
        return null;
    }

    private static View buildStrip(Context context, int pages) {
        LinearLayout strip = new LinearLayout(context);
        strip.setOrientation(LinearLayout.HORIZONTAL);
        strip.setGravity(Gravity.CENTER);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0x33000000);
        bg.setCornerRadius(dp(context, 6f));
        strip.setBackground(bg);
        strip.setPadding(dp(context, 8f), 0, dp(context, 8f), 0);
        strip.setClickable(true);
        strip.setContentDescription("切换应用音量页");
        strip.setOnClickListener(v -> switchPage(1));
        for (int i = 0; i < pages; i++) {
            View dot = new View(context);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(context, 5f),
                    dp(context, 5f));
            lp.leftMargin = dp(context, 2f);
            lp.rightMargin = dp(context, 2f);
            dot.setLayoutParams(lp);
            final int page = i;
            dot.setClickable(true);
            dot.setContentDescription("第 " + (i + 1) + " 页");
            dot.setOnClickListener(v -> setPage(page));
            strip.addView(dot);
        }
        return strip;
    }

    private static void updateDots() {
        View strip = sStrip;
        if (!(strip instanceof LinearLayout)) return;
        LinearLayout layout = (LinearLayout) strip;
        for (int i = 0; i < layout.getChildCount(); i++) {
            GradientDrawable shape = new GradientDrawable();
            shape.setShape(GradientDrawable.OVAL);
            shape.setColor(i == sPage ? 0xFFFFFFFF : 0x66FFFFFF);
            layout.getChildAt(i).setBackground(shape);
        }
    }

    private static void switchPage(int delta) {
        int pages = totalPages();
        if (pages <= 1) return;
        int next = (sPage + delta + pages) % pages;
        if (next == sPage) return;
        animateToPage(next, delta);
    }

    private static void setPage(int page) {
        int pages = totalPages();
        if (page < 0 || page >= pages || page == sPage) return;
        animateToPage(page, page > sPage ? 1 : -1);
    }

    /**
     * Slides the column strip out, rebuilds it for {@code next} and slides it back in. The
     * container is the stock expanded columns container, so the dots stay put while only the
     * columns move.
     */
    private static void animateToPage(int next, int delta) {
        if (sPageAnimating) return;
        Object controller = sController;
        ViewGroup container = controller == null ? null : expandedContainer(controller);
        Context ctx = context();
        if (container == null || ctx == null || container.getWidth() == 0) {
            sPage = next;
            apply();
            return;
        }
        sPageAnimating = true;
        final float width = container.getWidth();
        final float shift = -delta * Math.min(width * 0.35f, dp(ctx, 84f));
        container.animate().cancel();
        container.animate().translationX(shift).alpha(0.25f).setDuration(90L)
                .withEndAction(() -> {
                    try {
                        Object current = sController;
                        if (current == null || !isExpanded(current) || !container.isAttachedToWindow()) {
                            sPageAnimating = false;
                            container.setTranslationX(0f);
                            container.setAlpha(1f);
                            return;
                        }
                        sPage = next;
                        apply();
                        container.setTranslationX(-shift * 0.8f);
                        container.setAlpha(0.25f);
                        container.animate().translationX(0f).alpha(1f).setDuration(140L)
                                .withEndAction(() -> {
                                    sPageAnimating = false;
                                    container.setTranslationX(0f);
                                    container.setAlpha(1f);
                                })
                                .start();
                    } catch (Throwable t) {
                        sPageAnimating = false;
                        container.setTranslationX(0f);
                        container.setAlpha(1f);
                        warn("page switch failed", t);
                    }
                })
                .start();
    }

    private static void cancelPageAnimation(ViewGroup container) {
        sPageAnimating = false;
        if (container == null) return;
        try {
            container.animate().cancel();
            container.setTranslationX(0f);
            container.setAlpha(1f);
        } catch (Throwable ignored) {
        }
    }

    private static void removeStrip() {
        if (sStrip != null) {
            ViewGroup parent = sStrip.getParent() instanceof ViewGroup
                    ? (ViewGroup) sStrip.getParent() : null;
            if (parent != null) parent.removeView(sStrip);
        }
        sStrip = null;
        sStripHost = null;
    }

    // ------------------------------------------------------------- reflection

    private static ViewGroup expandedContainer(Object controller) {
        Object value = Reflect.getField(controller, "mVolumeContentColumns");
        if (value instanceof ViewGroup) return (ViewGroup) value;
        value = Reflect.getField(controller, "mColumnsExpanded");
        if (value instanceof ViewGroup) return (ViewGroup) value;
        Object view = Reflect.getField(controller, "mVolumeView");
        if (view instanceof View) {
            Object group = Reflect.getField(view, "mVolumeColumns");
            if (group != null) {
                Object expanded = Reflect.getField(group, "mColumnsExpanded");
                if (expanded instanceof ViewGroup) return (ViewGroup) expanded;
            }
            int id = pluginId(((View) view).getContext(), "volume_dialog_columns");
            if (id != 0) {
                View found = ((View) view).findViewById(id);
                if (found instanceof ViewGroup) return (ViewGroup) found;
            }
        }
        return null;
    }

    private static int pluginId(Context context, String name) {
        try {
            return context.getResources().getIdentifier(name, "id", PLUGIN);
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private static List<?> controllerColumns(Object controller) {
        Object value = Reflect.getField(controller, "mColumns");
        if (value instanceof List) return (List<?>) value;
        return null;
    }

    private static boolean isExpanded(Object controller) {
        Object value = Reflect.getField(controller, "mExpanded");
        if (value instanceof Boolean) return (Boolean) value;
        try {
            Method method = Reflect.findMethodExact(controller.getClass(), "isExpanded");
            if (method != null) {
                Object result = method.invoke(controller);
                if (result instanceof Boolean) return (Boolean) result;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static View columnView(Object column) {
        Object value = invokeNoArg(column, "getView");
        if (value instanceof View) return (View) value;
        value = Reflect.getField(column, "view");
        return value instanceof View ? (View) value : null;
    }

    private static <T> T findChild(View root, Class<T> type) {
        if (type.isInstance(root)) return type.cast(root);
        if (!(root instanceof ViewGroup)) return null;
        ViewGroup group = (ViewGroup) root;
        for (int i = 0; i < group.getChildCount(); i++) {
            T found = findChild(group.getChildAt(i), type);
            if (found != null) return found;
        }
        return null;
    }

    private static View findSeekBar(View root) {
        if (root instanceof SeekBar) return root;
        if (!(root instanceof ViewGroup)) return null;
        ViewGroup group = (ViewGroup) root;
        for (int i = 0; i < group.getChildCount(); i++) {
            View found = findSeekBar(group.getChildAt(i));
            if (found != null) return found;
        }
        return null;
    }

    private static View findProgressView(View root) {
        if (root.getClass().getName().endsWith("MiuiVolumeSeekBarProgressView")) return root;
        if (!(root instanceof ViewGroup)) return null;
        ViewGroup group = (ViewGroup) root;
        for (int i = 0; i < group.getChildCount(); i++) {
            View found = findProgressView(group.getChildAt(i));
            if (found != null) return found;
        }
        return null;
    }

    private static Object invokeNoArg(Object target, String name) {
        if (target == null) return null;
        try {
            Method method = Reflect.findMethodExact(target.getClass(), name);
            return method == null ? null : method.invoke(target);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Context context() {
        Context context = sContext;
        if (context != null) return context;
        Object controller = sController;
        if (controller != null) {
            Object value = Reflect.getField(controller, "mContext");
            if (value instanceof Context) {
                sContext = (Context) value;
                return sContext;
            }
            Object volumeView = Reflect.getField(controller, "mVolumeView");
            if (volumeView instanceof View) {
                sContext = ((View) volumeView).getContext();
                return sContext;
            }
        }
        return null;
    }

    private static AudioManager audioManager() {
        AudioManager manager = sAudio;
        if (manager != null) return manager;
        Context context = context();
        if (context == null) return null;
        try {
            // The plugin context's getApplicationContext() returns null; never call it directly.
            Context app = Ui.safeApp(context);
            manager = (AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
            sAudio = manager;
        } catch (Throwable ignored) {
        }
        return manager;
    }

    private static int dp(Context context, float value) {
        if (context == null) return Math.round(value * 3f);
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    private static void log(String message) {
        try {
            MiuiVolumeHooks.logInfo(message);
        } catch (Throwable ignored) {
            Log.i(TAG, message);
        }
    }

    private static void warn(String message, Throwable t) {
        try {
            MiuiVolumeHooks.logWarning(message, t);
        } catch (Throwable ignored) {
            Log.w(TAG, message, t);
        }
    }
}