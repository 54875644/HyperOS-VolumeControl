package com.hyperos.volumecontrol.xposed.ui;

import android.app.Dialog;
import android.content.Context;
import android.media.AudioManager;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.Toast;

import com.hyperos.volumecontrol.shared.VolumeState;
import com.hyperos.volumecontrol.xposed.StateClient;

import java.lang.ref.WeakReference;
import java.util.Iterator;
import java.util.concurrent.CopyOnWriteArrayList;

/** Injects the lock toggle into the native volume dialog and keeps all dialogs in sync. */
public final class LockUi {
    private static final String TAG_LOCK_OVERLAY = "hyper_volume_lock_overlay";
    private static final java.util.Set<View> INJECTED_GROUPS =
            java.util.Collections.newSetFromMap(new java.util.WeakHashMap<>());
    private static final java.util.Set<View> BOUND_SLIDERS =
            java.util.Collections.newSetFromMap(new java.util.WeakHashMap<>());
    private static final CopyOnWriteArrayList<WeakReference<Dialog>> DIALOGS = new CopyOnWriteArrayList<>();
    private static volatile boolean sListening = false;

    private LockUi() {
    }

    public static void init() {
        if (sListening) return;
        sListening = true;
        StateClient.addListener(state -> refreshAllDialogs());
    }

    public static boolean isVolumeDialog(Dialog dialog) {
        if (dialog == null) return false;
        String name = dialog.getClass().getName();
        return name.startsWith("com.android.systemui.volume.") && name.contains("VolumeDialog");
    }

    public static void onDialogShown(Dialog dialog) {
        if (dialog == null) return;
        ensureInjected(dialog);
        remember(dialog);
        refreshDialog(dialog);
    }

    private static void remember(Dialog dialog) {
        synchronized (DIALOGS) {
            for (WeakReference<Dialog> ref : DIALOGS) {
                if (ref.get() == dialog) return;
            }
            DIALOGS.add(new WeakReference<>(dialog));
        }
    }

    public static void ensureInjected(Dialog dialog) {
        if (dialog == null) return;
        try {
            Context context = dialog.getContext();
            int idNew = context.getResources().getIdentifier(
                    "volume_dialog_settings", "id", "com.android.systemui");
            View settings = idNew == 0 ? null : dialog.findViewById(idNew);
            if (settings == null) {
                int idLegacy = context.getResources().getIdentifier(
                        "settings", "id", "com.android.systemui");
                if (idLegacy != 0) settings = dialog.findViewById(idLegacy);
            }
            if (settings == null) return;
            ViewParent parent = settings.getParent();
            if (!(parent instanceof ViewGroup)) return;
            ViewGroup group = (ViewGroup) parent;
            if (INJECTED_GROUPS.contains(group) || hasLockView(group)) return;

            LinearLayout column = new LinearLayout(context);
            column.setOrientation(LinearLayout.VERTICAL);
            column.setGravity(Gravity.CENTER_HORIZONTAL);
            ViewGroup.LayoutParams oldLp = settings.getLayoutParams();
            int w = oldLp != null && oldLp.width > 0 ? oldLp.width : Ui.dp(context, 40f);
            int h = oldLp != null && oldLp.height > 0 ? oldLp.height : Ui.dp(context, 40f);
            group.removeView(settings);
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(w, h);
            slp.gravity = Gravity.CENTER_HORIZONTAL;
            column.addView(settings, slp);

            LockToggleView lock = new LockToggleView(context);
            LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                    Ui.dp(context, 40f), Ui.dp(context, 40f));
            llp.gravity = Gravity.CENTER_HORIZONTAL;
            llp.topMargin = Ui.dp(context, 2f);
            column.addView(lock, llp);
            lock.setOnClickListener(v -> toggleLock(v.getContext()));

            ViewGroup.LayoutParams columnLp;
            if (group instanceof FrameLayout) {
                FrameLayout.LayoutParams flp = new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                flp.gravity = Gravity.CENTER_HORIZONTAL;
                columnLp = flp;
            } else {
                columnLp = new ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            }
            group.addView(column, columnLp);
            INJECTED_GROUPS.add(group);
        } catch (Throwable ignored) {
        }
    }

    private static boolean hasLockView(ViewGroup group) {
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            if (child instanceof LockToggleView) return true;
            if (child instanceof ViewGroup && containsLock((ViewGroup) child)) return true;
        }
        return false;
    }

    private static boolean containsLock(ViewGroup group) {
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            if (child instanceof LockToggleView) return true;
            if (child instanceof ViewGroup && containsLock((ViewGroup) child)) return true;
        }
        return false;
    }

    public static void refreshAllDialogs() {
        Iterator<WeakReference<Dialog>> it = DIALOGS.iterator();
        while (it.hasNext()) {
            Dialog dialog = it.next().get();
            if (dialog == null) {
                it.remove();
                continue;
            }
            if (dialog.isShowing()) {
                refreshDialog(dialog);
            }
        }
    }

    public static void refreshDialog(Dialog dialog) {
        if (dialog == null) return;
        try {
            Context context = dialog.getContext();
            View root = dialog.getWindow() != null ? dialog.getWindow().getDecorView() : null;
            if (root == null) return;
            LockToggleView lock = findLock(root);
            VolumeState state = StateClient.get();
            boolean feature = state.enabled;
            boolean locked = feature && state.locked;
            if (lock != null) {
                lock.setVisibility(feature ? View.VISIBLE : View.GONE);
                lock.setLocked(locked);
            }
            int idContainer = context.getResources().getIdentifier(
                    "volume_dialog_main_slider_container", "id", "com.android.systemui");
            View slider = idContainer == 0 ? null : dialog.findViewById(idContainer);
            if (slider == null) {
                int idSlider = context.getResources().getIdentifier(
                        "volume_dialog_slider", "id", "com.android.systemui");
                slider = idSlider == 0 ? null : dialog.findViewById(idSlider);
            }
            if (slider != null) {
                slider.setAlpha(locked ? 0.42f : 1f);
                slider.setContentDescription(locked ? "媒体音量已锁定" : null);
                ViewGroup rootGroup = root instanceof ViewGroup ? (ViewGroup) root : null;
                if (rootGroup != null) {
                    updateLockOverlay(rootGroup, slider, locked);
                }
            }
        } catch (Throwable ignored) {
        }
    }


    /**
     * A plain OnTouchListener on the slider container does not intercept touches that are
     * delivered to its Compose child. Cover the slider area with a transparent touch shield
     * while locked so the main panel cannot be dragged either.
     */
    private static void updateLockOverlay(ViewGroup root, View slider, boolean locked) {
        View overlay = root.findViewWithTag(TAG_LOCK_OVERLAY);
        if (overlay == null) {
            if (!locked) return;
            overlay = new View(root.getContext());
            overlay.setTag(TAG_LOCK_OVERLAY);
            overlay.setBackgroundColor(0x00000000);
            overlay.setClickable(true);
            overlay.setFocusable(false);
            overlay.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            overlay.setOnTouchListener((v, event) -> true);
            root.addView(overlay, new ViewGroup.LayoutParams(1, 1));
            bindOverlayToSlider(root, slider, overlay);
        }
        if (BOUND_SLIDERS.add(slider)) {
            root.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
                View o = root.findViewWithTag(TAG_LOCK_OVERLAY);
                if (o != null) syncOverlay(o, root, slider);
            });
            slider.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
                View o = root.findViewWithTag(TAG_LOCK_OVERLAY);
                if (o != null) syncOverlay(o, root, slider);
            });
        }
        if (locked) {
            overlay.setVisibility(View.VISIBLE);
            overlay.bringToFront();
            syncOverlay(overlay, root, slider);
            overlay.post(() -> {
                View o = root.findViewWithTag(TAG_LOCK_OVERLAY);
                if (o != null && o.getVisibility() == View.VISIBLE) syncOverlay(o, root, slider);
            });
        } else {
            overlay.setVisibility(View.GONE);
        }
    }

    private static void bindOverlayToSlider(ViewGroup root, View slider, View overlay) {
        if (overlay.getLayoutParams() != null) {
            overlay.getLayoutParams().width = Math.max(1, slider.getWidth());
            overlay.getLayoutParams().height = Math.max(1, slider.getHeight());
        }
    }

    private static void syncOverlay(View overlay, ViewGroup root, View slider) {
        try {
            if (slider.getWidth() <= 0 || slider.getHeight() <= 0) return;
            ViewGroup.LayoutParams lp = overlay.getLayoutParams();
            if (lp != null) {
                if (lp.width != slider.getWidth() || lp.height != slider.getHeight()) {
                    lp.width = slider.getWidth();
                    lp.height = slider.getHeight();
                    overlay.setLayoutParams(lp);
                }
            }
            float x = slider.getLeft();
            float y = slider.getTop();
            int[] rootLoc = new int[2];
            int[] sliderLoc = new int[2];
            root.getLocationOnScreen(rootLoc);
            slider.getLocationOnScreen(sliderLoc);
            x += sliderLoc[0] - rootLoc[0];
            y += sliderLoc[1] - rootLoc[1];
            overlay.setX(x);
            overlay.setY(y);
        } catch (Throwable ignored) {
        }
    }

    private static LockToggleView findLock(View view) {
        if (view instanceof LockToggleView) return (LockToggleView) view;
        if (view instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) view;
            for (int i = 0; i < g.getChildCount(); i++) {
                LockToggleView found = findLock(g.getChildAt(i));
                if (found != null) return found;
            }
        }
        return null;
    }

    private static void toggleLock(Context context) {
        VolumeState state = StateClient.get();
        boolean locked = state.enabled && state.locked;
        if (locked) {
            StateClient.setLockedAsync(false, state.lockedIndex, state.lockedMax);
            toast(context, "已解锁媒体音量");
            return;
        }
        try {
            AudioManager am = (AudioManager) context.getApplicationContext()
                    .getSystemService(Context.AUDIO_SERVICE);
            int index = am != null ? am.getStreamVolume(AudioManager.STREAM_MUSIC) : 0;
            int max = am != null ? am.getStreamMaxVolume(AudioManager.STREAM_MUSIC) : 0;
            int percent = max > 0 ? Math.round(index * 100f / max) : 0;
            StateClient.setLockedAsync(true, index, max);
            toast(context, "媒体音量已锁定（" + percent + "%）");
        } catch (Throwable t) {
            toast(context, "无法锁定媒体音量");
        }
    }

    private static void toast(Context context, String text) {
        try {
            Toast.makeText(context.getApplicationContext(), text, Toast.LENGTH_SHORT).show();
        } catch (Throwable ignored) {
        }
    }
}