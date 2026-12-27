package com.hyperos.volumecontrol.xposed;

import android.content.Context;
import android.content.res.Resources;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.media.AudioPlaybackConfiguration;
import android.os.Handler;
import android.os.Looper;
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

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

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
    private static final int PAGE_SIZE = 5;
    private static final int APP_STREAM_BASE = 1000;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final List<View> OWN_VIEWS = new ArrayList<>();
    private static final List<Object> OWN_OBJECTS = new ArrayList<>();
    private static final Map<View, int[]> SAVED_LAYOUT = new HashMap<>();
    private static final Set<View> HIDDEN_SYSTEM_COLUMNS =
            Collections.newSetFromMap(new IdentityHashMap<View, Boolean>());

    private static volatile Object sController;
    private static volatile Context sContext;
    private static volatile AudioManager sAudio;
    private static volatile boolean sCallbackRegistered;
    private static volatile boolean sApplying;
    private static Class<?> sColumnClass;
    private static View sStrip;
    private static ViewGroup sStripHost;
    private static int sPage;
    private static long sInternalUntil;
    private static List<AudioApps.AppEntry> sApps = new ArrayList<>();

    private static final Runnable RELOAD_AND_APPLY = () -> {
        reload();
        apply();
    };

    private AppVolumeColumns() {
    }

    /** Called when the stock panel window is shown. */
    public static void onPanelShown(Object controller) {
        remember(controller);
        registerPlaybackCallback();
        sPage = 0;
        MAIN.postDelayed(RELOAD_AND_APPLY, 60L);
    }

    /** Called after the native expanded/collapsed transition. */
    public static void onExpandedChanged(Object controller) {
        remember(controller);
        registerPlaybackCallback();
        MAIN.postDelayed(AppVolumeColumns::apply, 40L);
    }

    /** Called when the native panel updates one of its own columns. */
    public static void onColumnUpdated(Object column) {
        if (column == null || !OWN_OBJECTS.contains(column)) return;
        View view = columnView(column);
        if (view != null) shrink(view, dp(view.getContext(), 48f));
    }

    private static void remember(Object controller) {
        if (controller != null) sController = controller;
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
        ViewGroup container = expandedContainer(controller);
        Context context = context();
        boolean expanded = isExpanded(controller);
        if (!expanded || context == null || container == null || !StateClient.get().enabled) {
            detach();
            return;
        }
        if (sApps.isEmpty()) reload();
        int pages = totalPages();
        if (sPage >= pages) sPage = 0;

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
        View mediaView = mediaColumn == null ? null : columnView(mediaColumn);
        // Native columns may sit inside their own wrapper, so work with the child of the
        // container rather than the column's inner view.
        View mediaHost = mediaView == null ? null : hostIn(container, mediaView);
        log("expand: native=" + nativeColumns.size() + " media=" + (mediaView != null)
                + " apps=" + sApps.size() + " pages=" + pages + " page=" + sPage);

        clearOwnViews(container);

        if (sPage == 0) {
            showSystemColumns(nativeColumns, true);
            restoreSystemWidth(container, nativeColumns);
            if (!sApps.isEmpty() && mediaHost != null) {
                if (addAppColumn(container, mediaHost, sApps.get(0), 0)) {
                    styleSystemColumns(container, nativeColumns);
                } else {
                    log("app column could not be added; keeping native columns");
                }
            }
        } else {
            showSystemColumns(nativeColumns, false);
            int base = 1 + (sPage - 1) * PAGE_SIZE;
            for (int i = 0; i < PAGE_SIZE; i++) {
                int index = base + i;
                if (index >= sApps.size()) break;
                addAppColumn(container, null, sApps.get(index), i);
            }
        }

        updateStrip(container, context, pages);
    }

    /** Restores the stock panel to its untouched state. */
    private static void detach() {
        Object controller = sController;
        ViewGroup container = controller == null ? null : expandedContainer(controller);
        if (container != null) clearOwnViews(container);
        removeStrip();
        if (controller != null) {
            List<?> columns = controllerColumns(controller);
            if (columns != null && container != null) {
                List<Object> list = new ArrayList<>(columns);
                showSystemColumns(list, true);
                restoreSystemWidth(container, list);
            }
        }
        sPage = 0;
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
                if (view.getParent() == null) {
                    container.addView(view, defaultParams());
                }
                host = hostIn(container, view);
                if (host != null && host.getParent() == container) wire(pluginColumn, entry);
            }
        }
        if (host == null || host.getParent() != container) {
            host = inflateColumn(container, entry);
            pluginColumn = null;
        }
        if (host == null) {
            log("no way to build an app column for " + entry.pkg);
            return false;
        }
        ViewGroup.LayoutParams lp = host.getLayoutParams();
        if (lp == null) lp = defaultParams();
        lp.width = dp(container.getContext(), 48f);
        if (lp instanceof ViewGroup.MarginLayoutParams) {
            ViewGroup.MarginLayoutParams margin = (ViewGroup.MarginLayoutParams) lp;
            margin.leftMargin = dp(container.getContext(), 3f);
            margin.rightMargin = dp(container.getContext(), 3f);
        }
        if (host.getParent() == container && afterView != null
                && afterView.getParent() == container) {
            int target = container.indexOfChild(afterView) + 1 + slot;
            target = Math.max(0, Math.min(target, container.getChildCount() - 1));
            if (container.indexOfChild(host) != target) {
                container.removeView(host);
                container.addView(host, Math.min(target, container.getChildCount()), lp);
            } else {
                host.setLayoutParams(lp);
            }
        } else if (host.getParent() == null) {
            int index = container.getChildCount();
            if (afterView != null && afterView.getParent() == container) {
                index = container.indexOfChild(afterView) + 1 + slot;
            }
            index = Math.max(0, Math.min(index, container.getChildCount()));
            container.addView(host, index, lp);
        } else {
            host.setLayoutParams(lp);
        }
        OWN_VIEWS.add(host);
        if (pluginColumn != null) OWN_OBJECTS.add(pluginColumn);
        log("app column added: " + entry.pkg + " native=" + (pluginColumn != null));
        return true;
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
            columnClass = Reflect.loadClass(container.getClass().getClassLoader(),
                    "com.android.systemui.miui.volume.VolumeColumn");
            if (columnClass == null) return null;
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
        if (init == null) return null;
        init.setAccessible(true);
        Class<?>[] types = init.getParameterTypes();
        Object[] args = new Object[6];
        for (int i = 0; i < 6; i++) {
            Class<?> type = types[i];
            if (type == int.class || type == Integer.class) {
                args[i] = APP_STREAM_BASE + slot;
            } else if (type == boolean.class || type == Boolean.class) {
                args[i] = Boolean.TRUE;
            } else if (Context.class.isAssignableFrom(type)) {
                args[i] = container.getContext();
            } else if (ViewGroup.class.isAssignableFrom(type)) {
                args[i] = container;
            } else {
                return null;
            }
        }
        init.invoke(column, args);
        return column;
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
            ImageView icon = (ImageView) iconObject;
            if (entry.icon != null) icon.setImageDrawable(entry.icon);
            icon.setContentDescription(entry.label);
            icon.setVisibility(View.VISIBLE);
        }
        Object title = Reflect.getField(column, "title");
        if (title instanceof TextView) ((TextView) title).setText(entry.label);
        View view = columnView(column);
        if (view != null) view.setContentDescription(entry.label);
        Object sliderObject = Reflect.getField(column, "slider");
        if (sliderObject instanceof SeekBar) {
            wireSlider((SeekBar) sliderObject, view, entry);
        }
        if (view != null) shrink(view, dp(view.getContext(), 48f));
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

    private static void styleSystemColumns(ViewGroup container, List<Object> columns) {
        for (Object column : columns) {
            View view = columnView(column);
            if (view == null) continue;
            View target = directChild(container, view);
            saveLayout(target);
            shrink(target, dp(view.getContext(), 48f));
            if (target != view) shrink(view, ViewGroup.LayoutParams.MATCH_PARENT);
        }
    }

    /** Walks up to the child of {@code container} that actually holds {@code view}. */
    private static View directChild(ViewGroup container, View view) {
        View current = view;
        for (int i = 0; i < 6 && current != null; i++) {
            Object parent = current.getParent();
            if (parent == container) return current;
            current = parent instanceof View ? (View) parent : null;
        }
        return view;
    }

    private static void shrink(View view, int width) {
        if (view == null) return;
        ViewGroup.LayoutParams lp = view.getLayoutParams();
        if (lp == null) return;
        if (lp instanceof LinearLayout.LayoutParams) {
            LinearLayout.LayoutParams linear = (LinearLayout.LayoutParams) lp;
            linear.width = width;
            linear.leftMargin = dp(view.getContext(), 3f);
            linear.rightMargin = dp(view.getContext(), 3f);
        } else if (lp instanceof ViewGroup.MarginLayoutParams) {
            ViewGroup.MarginLayoutParams margin = (ViewGroup.MarginLayoutParams) lp;
            margin.width = width;
            margin.leftMargin = dp(view.getContext(), 3f);
            margin.rightMargin = dp(view.getContext(), 3f);
        } else {
            lp.width = width;
        }
        view.setLayoutParams(lp);
    }

    private static void saveLayout(View view) {
        if (view == null || SAVED_LAYOUT.containsKey(view)) return;
        ViewGroup.LayoutParams lp = view.getLayoutParams();
        if (lp == null) return;
        int left = 0;
        int right = 0;
        if (lp instanceof ViewGroup.MarginLayoutParams) {
            left = ((ViewGroup.MarginLayoutParams) lp).leftMargin;
            right = ((ViewGroup.MarginLayoutParams) lp).rightMargin;
        }
        SAVED_LAYOUT.put(view, new int[]{lp.width, lp.height, left, right});
    }

    private static void restoreSystemWidth(ViewGroup container, List<Object> columns) {
        for (Object column : columns) {
            View view = columnView(column);
            if (view == null) continue;
            View target = directChild(container, view);
            int[] saved = SAVED_LAYOUT.remove(target);
            if (saved == null) continue;
            ViewGroup.LayoutParams lp = target.getLayoutParams();
            if (lp == null) continue;
            lp.width = saved[0];
            lp.height = saved[1];
            if (lp instanceof ViewGroup.MarginLayoutParams) {
                ((ViewGroup.MarginLayoutParams) lp).leftMargin = saved[2];
                ((ViewGroup.MarginLayoutParams) lp).rightMargin = saved[3];
            }
            target.setLayoutParams(lp);
        }
    }

    private static void showSystemColumns(List<Object> columns, boolean visible) {
        for (Object column : columns) {
            View view = columnView(column);
            if (view == null) continue;
            if (visible) {
                if (HIDDEN_SYSTEM_COLUMNS.remove(view)) view.setVisibility(View.VISIBLE);
            } else {
                HIDDEN_SYSTEM_COLUMNS.add(view);
                view.setVisibility(View.GONE);
            }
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
        if (sStrip == null || sStripHost != host) {
            removeStrip();
            sStrip = buildStrip(context, pages);
            sStripHost = host;
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(context, 18f),
                    Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            lp.bottomMargin = dp(context, 2f);
            host.addView(sStrip, lp);
            updateDots();
        }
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
        bg.setCornerRadius(dp(context, 9f));
        strip.setBackground(bg);
        strip.setPadding(dp(context, 8f), 0, dp(context, 8f), 0);
        for (int i = 0; i < pages; i++) {
            View dot = new View(context);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(context, 5f),
                    dp(context, 5f));
            lp.leftMargin = dp(context, 2f);
            lp.rightMargin = dp(context, 2f);
            dot.setLayoutParams(lp);
            strip.addView(dot);
        }
        strip.setOnTouchListener(new View.OnTouchListener() {
            private float downX;

            @Override
            public boolean onTouch(View v, MotionEvent event) {
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downX = event.getX();
                        return true;
                    case MotionEvent.ACTION_UP:
                        float dx = event.getX() - downX;
                        if (dx < -dp(context, 12f)) {
                            switchPage(1);
                        } else if (dx > dp(context, 12f)) {
                            switchPage(-1);
                        } else {
                            switchPage(1);
                        }
                        return true;
                    default:
                        return true;
                }
            }
        });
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
        sPage = next;
        apply();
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
            View found = ((View) view).findViewById(0x7f0a050c);
            if (found instanceof ViewGroup) return (ViewGroup) found;
        }
        return null;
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
            manager = (AudioManager) context.getApplicationContext()
                    .getSystemService(Context.AUDIO_SERVICE);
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
