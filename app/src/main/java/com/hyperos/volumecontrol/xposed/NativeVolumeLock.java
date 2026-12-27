package com.hyperos.volumecontrol.xposed;

import android.media.AudioManager;
import android.view.View;
import android.view.ViewGroup;
import android.widget.SeekBar;

import com.hyperos.volumecontrol.shared.VolumeState;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Keeps the native MIUI media column from being dragged while the module lock is active.
 *
 * <p>The system's own slider is not an {@code AudioManager} caller, so the audio hook alone can
 * stop the value from changing but cannot stop the slider from moving. This class adds a
 * transparent touch shield over the media column and disables its seekbar until the user unlocks
 * the volume.</p>
 */
public final class NativeVolumeLock {
    private static final Set<View> SHIELDS = Collections.newSetFromMap(new WeakHashMap<>());
    private static final Map<View, Boolean> PREVIOUS_ENABLED = new WeakHashMap<>();
    private static volatile WeakReference<Object> sController;

    private NativeVolumeLock() {
    }

    public static void setController(Object controller) {
        if (controller == null) return;
        sController = new WeakReference<>(controller);
        refreshCurrent();
    }

    public static void refreshCurrent() {
        Object controller = sController == null ? null : sController.get();
        applyController(controller);
    }

    private static void applyController(Object controller) {
        if (controller == null) return;
        try {
            Object columns = Reflect.getField(controller, "mColumns");
            if (!(columns instanceof Iterable)) return;
            for (Object column : (Iterable<?>) columns) {
                if (column != null) applyColumn(column);
            }
            Object temp = Reflect.getField(controller, "mTempColumn");
            if (temp != null) applyColumn(temp);
        } catch (Throwable ignored) {
        }
    }

    public static void applyColumn(Object column) {
        if (column == null) return;
        try {
            if (!isMediaColumn(column)) return;
            VolumeState state = StateClient.get();
            boolean locked = state.enabled && state.locked;
            Object slider = Reflect.getField(column, "slider");
            Object columnView = Reflect.getField(column, "view");
            if (slider instanceof View) {
                if (locked) {
                    synchronized (PREVIOUS_ENABLED) {
                        if (!PREVIOUS_ENABLED.containsKey(slider)) {
                            PREVIOUS_ENABLED.put((View) slider, ((View) slider).isEnabled());
                        }
                    }
                    ((View) slider).setEnabled(false);
                    ((View) slider).setAlpha(0.45f);
                } else {
                    synchronized (PREVIOUS_ENABLED) {
                        Boolean previous = PREVIOUS_ENABLED.remove(slider);
                        if (previous != null) ((View) slider).setEnabled(previous);
                    }
                    ((View) slider).setAlpha(1f);
                }
            }
            ViewGroup parent = null;
            if (columnView instanceof ViewGroup) {
                parent = (ViewGroup) columnView;
            } else if (columnView instanceof View) {
                Object p = ((View) columnView).getParent();
                if (p instanceof ViewGroup) parent = (ViewGroup) p;
            }
            if (parent != null) setShield(parent, locked);
        } catch (Throwable ignored) {
        }
    }

    private static void setShield(ViewGroup parent, boolean locked) {
        View shield = null;
        synchronized (SHIELDS) {
            for (View candidate : SHIELDS) {
                if (candidate.getParent() == parent) {
                    shield = candidate;
                    break;
                }
            }
        }
        if (locked) {
            if (shield != null) {
                shield.setVisibility(View.VISIBLE);
                shield.bringToFront();
                return;
            }
            View view = new View(parent.getContext());
            view.setBackgroundColor(0x00000000);
            view.setClickable(true);
            view.setFocusable(false);
            view.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            view.setOnTouchListener((v, event) -> true);
            parent.addView(view, new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            view.bringToFront();
            synchronized (SHIELDS) {
                SHIELDS.add(view);
            }
        } else {
            if (shield != null) {
                parent.removeView(shield);
                synchronized (SHIELDS) {
                    SHIELDS.remove(shield);
                }
            }
        }
    }

    static boolean isMediaColumn(Object column) {
        Object stream = invokeNoArg(column, "getStream");
        if (!(stream instanceof Integer)) stream = Reflect.getField(column, "mStream");
        if (!(stream instanceof Integer)) stream = Reflect.getField(column, "stream");
        if (!(stream instanceof Integer)) stream = Reflect.getField(column, "mStreamType");
        return stream instanceof Integer && (Integer) stream == AudioManager.STREAM_MUSIC;
    }

    private static Object invokeNoArg(Object target, String name) {
        try {
            Method m = Reflect.findMethodExact(target.getClass(), name);
            if (m == null) return null;
            return m.invoke(target);
        } catch (Throwable ignored) {
            return null;
        }
    }
}
