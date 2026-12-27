package com.hyperos.volumecontrol.xposed;

import android.content.Context;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.media.AudioPlaybackConfiguration;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.SeekBar;

import com.hyperos.volumecontrol.xposed.ui.AudioApps;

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
 * animation are left untouched. When the module is off, or there is nothing playing, the stock
 * four columns stay exactly as they are.</p>
 */
public final class AppVolumeColumns {
    private static final String TAG = "VolumeControl/Apps";
    private static final int PAGE_SIZE = 5;
    private static final int APP_STREAM_BASE = 1000;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final List<Object> OWN_COLUMNS = new ArrayList<>();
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
        reload(true);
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

    /** Called when the native panel updates one of its columns. */
    public static void onColumnUpdated(Object column) {
        if (column == null) return;
        if (OWN_COLUMNS.contains(column)) {
            View view = columnView(column);
            if (view != null) styleApplicationColumn(view, true);
        }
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

    private static void reload(boolean rebuild) {
        Context context = context();
        AudioManager am = audioManager();
        if (context == null || am == null) return;
        try {
            List<AudioPlaybackConfiguration> configs = am.getActivePlaybackConfigurations();
            sApps = AudioApps.load(context, configs);
        } catch (Throwable t) {
            sApps = new ArrayList<>();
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
        com.hyperos.volumecontrol.shared.VolumeState state = StateClient.get();
        if (!expanded || context == null || container == null || !state.enabled) {
            detach(context);
            return;
        }
        if (sApps.isEmpty()) reload(false);
        int pages = totalPages();
        if (sPage >= pages) sPage = 0;

        // Collect the native columns of the current page.
        List<Object> nativeColumns = new ArrayList<>();
        Object mediaColumn = null;
        List<?> columns = controllerColumns(controller);
        if (columns != null) {
            for (Object column : columns) {
                if (column == null) continue;
                nativeColumns.add(column);
                if (isMediaColumn(column)) mediaColumn = column;
            }
        }
        View mediaView = mediaColumn == null ? null : columnView(mediaColumn);

        clearOwnColumns(container);

        if (sPage == 0) {
            showSystemColumns(nativeColumns, true);
            restoreSystemWidth(container, nativeColumns);
            if (!sApps.isEmpty()) {
                AudioApps.AppEntry entry = sApps.get(0);
                addColumn(container, mediaView, entry, 0);
                styleSystemColumns(container, nativeColumns);
            }
        } else {
            showSystemColumns(nativeColumns, false);
            int base = 1 + (sPage - 1) * PAGE_SIZE;
            for (int i = 0; i < PAGE_SIZE; i++) {
                int index = base + i;
                if (index >= sApps.size()) break;
                addColumn(container, null, sApps.get(index), i);
            }
        }

        updateStrip(container, context, pages);
    }

    /** Restores the stock panel to its untouched state. */
    private static void detach(Context context) {
        ViewGroup container = sController == null ? null : expandedContainer(sController);
        if (container != null) clearOwnColumns(container);
        removeStrip();
        if (sController != null) {
            List<?> columns = controllerColumns(sController);
            if (columns != null && container != null) {
                List<Object> list = new ArrayList<>(columns);
                showSystemColumns(list, true);
                restoreSystemWidth(container, list);
            }
        }
        sPage = 0;
    }

    // ---------------------------------------------------------------- columns

    private static void clearOwnColumns(ViewGroup container) {
        for (Object column : new ArrayList<>(OWN_COLUMNS)) {
            View host = columnContainer(column);
            View view = columnView(column);
            if (host != null && host.getParent() == container) {
                container.removeView(host);
            } else if (view != null && view.getParent() == container) {
                container.removeView(view);
            }
        }
        OWN_COLUMNS.clear();
    }

    private static void addColumn(ViewGroup container, View mediaView, AudioApps.AppEntry entry,
                                 int pageSlot) {
        try {
            Object column = newColumn(container, entry, pageSlot);
            if (column == null) return;
            View view = columnView(column);
            View host = columnContainer(column);
            if (host == null) host = view;
            if (host == null) return;
            ViewGroup.LayoutParams lp = host.getLayoutParams();
            if (lp == null) {
                lp = new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.MATCH_PARENT);
            }
            int width = columnWidth(host.getContext());
            if (lp instanceof LinearLayout.LayoutParams) {
                LinearLayout.LayoutParams linear = (LinearLayout.LayoutParams) lp;
                linear.width = width;
                linear.height = Math.max(linear.height, 0);
                int gap = dp(host.getContext(), 3f);
                linear.leftMargin = gap;
                linear.rightMargin = gap;
                linear.gravity = Gravity.CENTER_HORIZONTAL;
            } else if (lp instanceof ViewGroup.MarginLayoutParams) {
                ViewGroup.MarginLayoutParams margin = (ViewGroup.MarginLayoutParams) lp;
                margin.width = width;
                int gap = dp(host.getContext(), 3f);
                margin.leftMargin = gap;
                margin.rightMargin = gap;
            } else {
                lp.width = width;
            }
            host.setLayoutParams(lp);

            int index = container.getChildCount();
            if (mediaView != null && mediaView.getParent() == container) {
                index = container.indexOfChild(mediaView) + 1 + pageSlot;
            }
            index = Math.max(0, Math.min(index, container.getChildCount()));
            container.addView(host, index, lp);
            OWN_COLUMNS.add(column);
        } catch (Throwable t) {
            warn("unable to add application column", t);
        }
    }

    private static Object newColumn(ViewGroup container, AudioApps.AppEntry entry, int slot) {
        Class<?> columnClass = sColumnClass;
        if (columnClass == null) {
            ClassLoader loader = container.getClass().getClassLoader();
            columnClass = Reflect.loadClass(loader, "com.android.systemui.miui.volume.VolumeColumn");
            if (columnClass == null) return null;
            sColumnClass = columnClass;
        }
        Object column = null;
        try {
            column = columnClass.getDeclaredConstructor().newInstance();
        } catch (Throwable t) {
            warn("VolumeColumn() unavailable", t);
            return null;
        }
        try {
            java.lang.reflect.Method init = columnClass.getDeclaredMethod("initColumn",
                    Context.class, ViewGroup.class, int.class, boolean.class, boolean.class,
                    boolean.class);
            init.setAccessible(true);
            init.invoke(column, container.getContext(), container,
                    APP_STREAM_BASE + slot, true, true, true);
        } catch (Throwable t) {
            warn("VolumeColumn.initColumn unavailable", t);
            return null;
        }
        wire(column, entry);
        return column;
    }

    private static void wire(Object column, AudioApps.AppEntry entry) {
        Object iconObject = Reflect.getField(column, "icon");
        if (!(iconObject instanceof ImageView)) iconObject = Reflect.getField(column, "mIcon");
        if (iconObject instanceof ImageView) {
            ImageView icon = (ImageView) iconObject;
            Drawable drawable = entry.icon;
            if (drawable != null) icon.setImageDrawable(drawable);
            icon.setContentDescription(entry.label);
            icon.setVisibility(View.VISIBLE);
        }
        View view = columnView(column);
        if (view != null) {
            view.setContentDescription(entry.label);
            styleApplicationColumn(view, true);
        }
        Object sliderObject = Reflect.getField(column, "slider");
        if (!(sliderObject instanceof SeekBar)) return;
        SeekBar slider = (SeekBar) sliderObject;
        AudioManager am = audioManager();
        float volume = AudioApps.readVolume(am, entry.pkg,
                StateClient.get().appVolumes.get(entry.pkg));
        slider.setOnSeekBarChangeListener(null);
        slider.setMax(1000);
        slider.setProgress(Math.round(volume * 1000f));
        Object progress = Reflect.getField(column, "progressView");
        if (progress != null) {
            try {
                java.lang.reflect.Method setMax = Reflect.findMethodExact(progress.getClass(),
                        "setMaxLevel", int.class);
                if (setMax != null) setMax.invoke(progress, 1000);
            } catch (Throwable ignored) {
            }
        }
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar bar, int progressValue, boolean fromUser) {
                if (!fromUser) return;
                sInternalUntil = System.currentTimeMillis() + 250L;
                AudioManager manager = audioManager();
                AudioApps.writeVolume(manager, entry.configs, progressValue / 1000f);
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

    private static void styleApplicationColumn(View view, boolean narrow) {
        if (!narrow) return;
        shrink(view, dp(view.getContext(), 48f));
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
        if (SAVED_LAYOUT.containsKey(view)) return;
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
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(context, 18f), Gravity.BOTTOM
                            | Gravity.CENTER_HORIZONTAL);
            lp.bottomMargin = dp(context, 2f);
            host.addView(sStrip, lp);
            updateDots(context, pages);
        } else {
            updateDots(context, pages);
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
        updateDots(context, pages);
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

    private static void updateDots(Context context, int pages) {
        View strip = sStrip;
        if (!(strip instanceof LinearLayout)) return;
        LinearLayout layout = (LinearLayout) strip;
        if (layout.getChildCount() != pages) return;
        for (int i = 0; i < layout.getChildCount(); i++) {
            View dot = layout.getChildAt(i);
            GradientDrawable shape = new GradientDrawable();
            shape.setShape(GradientDrawable.OVAL);
            shape.setColor(i == sPage ? 0xFFFFFFFF : 0x66FFFFFF);
            dot.setBackground(shape);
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
            java.lang.reflect.Method method = Reflect.findMethodExact(controller.getClass(),
                    "isExpanded");
            if (method != null) {
                Object result = method.invoke(controller);
                if (result instanceof Boolean) return (Boolean) result;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static boolean isMediaColumn(Object column) {
        return NativeVolumeLock.isMediaColumn(column);
    }

    private static View columnView(Object column) {
        Object value = invokeNoArg(column, "getView");
        if (value instanceof View) return (View) value;
        value = Reflect.getField(column, "view");
        return value instanceof View ? (View) value : null;
    }

    private static View columnContainer(Object column) {
        Object value = invokeNoArg(column, "getColumnView");
        if (value instanceof View) return (View) value;
        Object view = Reflect.getField(column, "view");
        if (view instanceof View) {
            Object parent = ((View) view).getParent();
            if (parent instanceof View) return (View) parent;
        }
        return null;
    }

    private static Object invokeNoArg(Object target, String name) {
        if (target == null) return null;
        try {
            java.lang.reflect.Method method = Reflect.findMethodExact(target.getClass(), name);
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
            View view = null;
            Object volumeView = Reflect.getField(controller, "mVolumeView");
            if (volumeView instanceof View) view = (View) volumeView;
            if (view != null) {
                sContext = view.getContext();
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

    private static int columnWidth(Context context) {
        return dp(context, 48f);
    }

    private static int dp(Context context, float value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    private static void warn(String message, Throwable t) {
        try {
            MiuiVolumeHooks.logWarning(message, t);
        } catch (Throwable ignored) {
            Log.w(TAG, message, t);
        }
    }

    private static void warn(String message) {
        warn(message, null);
    }
}
