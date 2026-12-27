package com.hyperos.volumecontrol.xposed.ui;

import android.content.Context;
import android.media.AudioManager;
import android.widget.Toast;

import com.hyperos.volumecontrol.shared.VolumeState;
import com.hyperos.volumecontrol.xposed.MiuiVolumeHooks;
import com.hyperos.volumecontrol.xposed.NativeVolumeLock;
import com.hyperos.volumecontrol.xposed.StateClient;

import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;

/** State and click handling for the media-volume lock capsule in the native panel. */
public final class LockUi {
    private static final Set<LockCircle> LOCKS = Collections.newSetFromMap(new WeakHashMap<>());
    private static volatile boolean sListening = false;

    private LockUi() {
    }

    public static void init() {
        if (sListening) return;
        sListening = true;
        StateClient.addListener(state -> refreshAll());
    }

    /** Register a capsule that should follow the module's lock state. */
    public static void register(LockCircle lock) {
        if (lock == null) return;
        synchronized (LOCKS) {
            LOCKS.add(lock);
        }
        refresh(lock);
    }

    public static void refresh(LockCircle lock) {
        if (lock == null) return;
        VolumeState state = StateClient.get();
        boolean feature = state.enabled;
        boolean locked = feature && state.locked;
        int visibility = feature ? android.view.View.VISIBLE : android.view.View.GONE;
        boolean changed = lock.getVisibility() != visibility || lock.isLocked() != locked;
        lock.setVisibility(visibility);
        lock.setLocked(locked);
        if (changed) MiuiVolumeHooks.resizePanel(lock);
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
        VolumeState state = StateClient.get();
        if (!state.enabled) return;
        if (state.locked) {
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
