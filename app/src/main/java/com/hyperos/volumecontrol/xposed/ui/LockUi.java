package com.hyperos.volumecontrol.xposed.ui;

import android.content.Context;
import android.media.AudioManager;
import android.view.View;
import android.widget.Toast;

import com.hyperos.volumecontrol.shared.Bridge;
import com.hyperos.volumecontrol.shared.VolumeState;
import com.hyperos.volumecontrol.xposed.NativeVolumeLock;
import com.hyperos.volumecontrol.xposed.StateClient;

import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/** State and click handling for the media-volume lock capsule in the native panel. */
public final class LockUi {
    private static final Set<LockCircle> LOCKS = Collections.newSetFromMap(new WeakHashMap<>());
    private static final Map<LockCircle, View> DIVIDERS = new WeakHashMap<>();
    private static volatile boolean sListening = false;
    private static volatile boolean sExpanded = false;

    private LockUi() {
    }

    public static void init() {
        if (sListening) return;
        sListening = true;
        StateClient.addListener(state -> refreshAll());
    }

    /** Tracks whether the stock panel is currently expanded; the lock row is collapsed-only. */
    public static void setExpanded(boolean expanded) {
        if (sExpanded == expanded) {
            refreshAll();
            return;
        }
        sExpanded = expanded;
        refreshAll();
    }

    /** Register a capsule and the spacer that follows it in the vertical ringer button column. */
    public static void register(LockCircle lock, View divider) {
        if (lock == null) return;
        synchronized (LOCKS) {
            LOCKS.add(lock);
            if (divider != null) DIVIDERS.put(lock, divider);
        }
        refresh(lock);
    }

    public static void refresh(LockCircle lock) {
        if (lock == null) return;
        VolumeState state = StateClient.get();
        boolean feature = state.enabled;
        boolean visible = feature && !sExpanded;
        boolean locked = feature && state.locked;
        lock.setVisibility(visible ? View.VISIBLE : View.GONE);
        lock.setLocked(locked);
        View divider;
        synchronized (LOCKS) {
            divider = DIVIDERS.get(lock);
        }
        if (divider != null) {
            divider.setVisibility(visible ? View.VISIBLE : View.GONE);
        }
    }

    public static void refreshAll() {
        synchronized (LOCKS) {
            for (LockCircle lock : LOCKS) {
                if (lock != null) refresh(lock);
            }
        }
        // Keep the native media column unavailable while the lock is active.
        NativeVolumeLock.refreshCurrent();
    }

    /** Toggles the media-volume lock; callable from the capsule's click listener. */
    public static void toggleLock(Context context) {
        if (context == null) return;
        // The plugin context is a PluginContextWrapper whose getApplicationContext() returns
        // null, so never call getApplicationContext() here — use the safe helper instead.
        Context app = Ui.safeApp(context);
        try {
            StateClient.ensureStarted(app, Bridge.TAG_SYSTEMUI);
        } catch (Throwable ignored) {
        }
        VolumeState state = StateClient.fetchNow(app);
        if (state == null) state = StateClient.get();
        if (state == null || !state.enabled) return;
        if (state.locked) {
            StateClient.setLockedAsync(false, state.lockedIndex, state.lockedMax);
            toast(app, "已解锁媒体音量");
            return;
        }
        try {
            AudioManager am = (AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
            if (am == null) {
                toast(app, "无法锁定媒体音量");
                return;
            }
            int index = am.getStreamVolume(AudioManager.STREAM_MUSIC);
            int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            int percent = max > 0 ? Math.round(index * 100f / max) : 0;
            StateClient.setLockedAsync(true, index, max);
            toast(app, "媒体音量已锁定（" + percent + "%）");
        } catch (Throwable t) {
            toast(app, "无法锁定媒体音量");
        }
    }

    private static void toast(Context context, String text) {
        try {
            Toast.makeText(context, text, Toast.LENGTH_SHORT).show();
        } catch (Throwable ignored) {
        }
    }
}