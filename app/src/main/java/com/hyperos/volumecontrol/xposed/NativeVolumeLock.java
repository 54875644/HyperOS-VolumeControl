package com.hyperos.volumecontrol.xposed;

import android.media.AudioManager;
import android.view.View;

import com.hyperos.volumecontrol.shared.VolumeState;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Keeps the native MIUI media column from being dragged while the module lock is active.
 *
 * <p>The system's own slider is not an {@code AudioManager} caller, so the audio hook alone can
 * stop the value from changing but cannot stop the slider from moving. This class disables the
 * native seekbar, dims it and installs a consuming touch listener until the user unlocks the
 * volume. It never adds a child view to the column: the column root is a wrap_content
 * FrameLayout, and a MATCH_PARENT overlay would stretch the whole volume panel to screen height.</p>
 */
public final class NativeVolumeLock {
    private static final Map<View, Boolean> PREVIOUS_ENABLED = new WeakHashMap<>();
    private static final View.OnTouchListener BLOCK_TOUCH = (v, event) -> true;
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
            if (!(slider instanceof View)) return;
            View view = (View) slider;
            View progressBg = asView(Reflect.getField(column, "progressViewBg"));
            View progress = asView(Reflect.getField(column, "progressView"));
            if (locked) {
                synchronized (PREVIOUS_ENABLED) {
                    if (!PREVIOUS_ENABLED.containsKey(view)) {
                        PREVIOUS_ENABLED.put(view, view.isEnabled());
                    }
                }
                view.setEnabled(false);
                view.setAlpha(0.45f);
                if (progressBg != null) progressBg.setAlpha(0.45f);
                if (progress != null) progress.setAlpha(0.45f);
                view.setOnTouchListener(BLOCK_TOUCH);
            } else {
                Boolean previous;
                synchronized (PREVIOUS_ENABLED) {
                    previous = PREVIOUS_ENABLED.remove(view);
                }
                view.setOnTouchListener(null);
                view.setEnabled(previous == null || previous);
                view.setAlpha(1f);
                if (progressBg != null) progressBg.setAlpha(1f);
                if (progress != null) progress.setAlpha(1f);
            }
        } catch (Throwable ignored) {
        }
    }

    private static View asView(Object value) {
        return value instanceof View ? (View) value : null;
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