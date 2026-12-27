package com.hyperos.volumecontrol.xposed;

import android.content.ContentResolver;
import android.content.Context;
import android.database.ContentObserver;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;

import com.hyperos.volumecontrol.shared.Bridge;
import com.hyperos.volumecontrol.shared.VolumeState;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Cross-process read/write cache for module settings.
 *
 * <p>SystemUI reads asynchronously and is refreshed through a ContentObserver; system_server uses
 * {@link #getSync(Context)} on first use and then the same observer-refreshed cache so physical
 * volume key handling never waits on a binder call after warm-up.</p>
 */
public final class StateClient {
    public interface Listener {
        void onStateChanged(VolumeState state);
    }

    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "HyperVolumeControl-bridge");
        t.setDaemon(true);
        return t;
    });

    private static final Object LOCK = new Object();
    private static final CopyOnWriteArrayList<Listener> LISTENERS = new CopyOnWriteArrayList<>();

    private static volatile VolumeState sState = VolumeState.DEFAULT;
    private static volatile boolean sLoaded = false;
    private static volatile long sLastAttempt = 0L;
    private static volatile long sLastVerify = 0L;
    private static volatile boolean sObserverRegistered = false;
    private static volatile boolean sStarted = false;
    private static volatile boolean sHookedMarked = false;
    private static final AtomicInteger sMarkAttempts = new AtomicInteger(0);
    private static volatile String sProcessTag = null;
    private static volatile Context sAppContext = null;
    private static final AtomicBoolean sRefreshQueued = new AtomicBoolean(false);
    private static Handler sMainHandler;

    private StateClient() {
    }

    public static VolumeState get() {
        return sState;
    }

    public static void ensureStarted(Context context, String processTag) {
        if (context == null) return;
        Context app = context.getApplicationContext();
        if (app == null) app = context;
        sAppContext = app;
        if (processTag != null) sProcessTag = processTag;
        boolean first;
        synchronized (LOCK) {
            first = !sStarted;
            sStarted = true;
            if (sMainHandler == null) {
                sMainHandler = new Handler(Looper.getMainLooper());
            }
            if (!sObserverRegistered) {
                sObserverRegistered = true;
                try {
                    app.getContentResolver().registerContentObserver(
                            Bridge.STATE_URI, false, new ContentObserver(sMainHandler) {
                                @Override
                                public void onChange(boolean selfChange) {
                                    refreshAsync();
                                }

                                @Override
                                public void onChange(boolean selfChange, Uri uri) {
                                    refreshAsync();
                                }
                            });
                } catch (Throwable ignored) {
                }
            }
        }
        if (first) {
            refreshAsync();
            markHookedOnce(app);
        }
    }

    public static void addListener(Listener listener) {
        if (listener != null && !LISTENERS.contains(listener)) {
            LISTENERS.add(listener);
        }
    }

    public static void removeListener(Listener listener) {
        if (listener != null) LISTENERS.remove(listener);
    }

    /** Retries the initial fetch if the provider was not ready yet. */
    public static void refreshIfNeeded() {
        if (!sLoaded && System.currentTimeMillis() - sLastAttempt > 1200L) {
            refreshAsync();
        }
    }

    /** Fetches state on a worker thread and publishes it on the main thread. */
    public static void refreshAsync() {
        final Context app = sAppContext;
        if (app == null) return;
        if (!sRefreshQueued.compareAndSet(false, true)) return;
        EXECUTOR.execute(() -> {
            try {
                sLastAttempt = System.currentTimeMillis();
                Bundle result = app.getContentResolver().call(
                        Bridge.STATE_URI, Bridge.METHOD_GET_STATE, null, null);
                if (result != null) {
                    VolumeState next = VolumeState.fromBundle(result);
                    sLoaded = true;
                    publish(next);
                }
            } catch (Throwable ignored) {
            } finally {
                sRefreshQueued.set(false);
            }
        });
    }

    /** Used only by system_server on first volume key; later calls hit the in-memory cache. */
    public static VolumeState getSync(Context context) {
        if (context != null) {
            ensureStarted(context, Bridge.TAG_SYSTEM);
        }
        if (!sLoaded && sAppContext != null) {
            long now = System.currentTimeMillis();
            if (now - sLastAttempt > 1500L) {
                synchronized (LOCK) {
                    if (!sLoaded && System.currentTimeMillis() - sLastAttempt > 1500L) {
                        sLastAttempt = System.currentTimeMillis();
                        try {
                            Bundle result = sAppContext.getContentResolver().call(
                                    Bridge.STATE_URI, Bridge.METHOD_GET_STATE, null, null);
                            if (result != null) {
                                sState = VolumeState.fromBundle(result);
                                sLoaded = true;
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }
        }
        return sState;
    }

    /**
     * Synchronously asks the module app for the latest settings.
     *
     * <p>Used only on the rare path where the local cache says the media volume is locked.  If the
     * cached state is stale (for example because a ContentObserver notification was missed after
     * the user unchecked the lock), this read prevents the old lock from sticking.  Returns
     * {@code null} when the provider cannot be reached; callers should fail open rather than keep
     * blocking volume keys because of a stale cache.</p>
     */
    public static VolumeState fetchNow(Context context) {
        if (context != null) {
            ensureStarted(context, null);
        }
        Context app = sAppContext;
        if (app == null) return null;
        try {
            Bundle result = app.getContentResolver().call(
                    Bridge.STATE_URI, Bridge.METHOD_GET_STATE, null, null);
            if (result == null) return null;
            VolumeState next = VolumeState.fromBundle(result);
            sLastAttempt = System.currentTimeMillis();
            sLoaded = true;
            publish(next);
            return next;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * Cheap stale-state guard for system_server: hits the provider at most once per
     * {@code minIntervalMs}, so a missed ContentObserver notification cannot leave a lock
     * silently ineffective, while repeated volume-key presses stay on the memory cache.
     * Returns {@code null} when the interval has not elapsed or the provider is unreachable.
     */
    public static VolumeState verifyLocked(Context context, long minIntervalMs) {
        long now = System.currentTimeMillis();
        if (now - sLastVerify < minIntervalMs) return null;
        sLastVerify = now;
        return fetchNow(context);
    }

    /** Optimistically updates the local cache; a background provider write syncs all processes. */
    public static void applyLocal(VolumeState state) {
        if (state == null) return;
        publish(state);
    }

    public static void writeAsync(String method, String arg, Bundle extras, VolumeState optimistic) {
        final Context app = sAppContext;
        if (optimistic != null) publish(optimistic);
        if (app == null) return;
        EXECUTOR.execute(() -> {
            try {
                Bundle result = app.getContentResolver().call(Bridge.STATE_URI, method, arg, extras);
                if (result != null) {
                    VolumeState next = VolumeState.fromBundle(result);
                    sLoaded = true;
                    publish(next);
                } else {
                    refreshAsync();
                }
            } catch (Throwable ignored) {
                refreshAsync();
            }
        });
    }

    public static void setAppVolumeAsync(String pkg, float volume) {
        VolumeState current = sState;
        VolumeState optimistic = current.withAppVolume(pkg, volume);
        Bundle extras = new Bundle();
        extras.putFloat(Bridge.EXTRA_VOLUME, volume);
        writeAsync(Bridge.METHOD_SET_APP_VOLUME, pkg, extras, optimistic);
    }

    public static void setLockedAsync(boolean locked, int index, int max) {
        VolumeState current = sState;
        VolumeState optimistic = current.withLocked(locked, index, max);
        Bundle extras = new Bundle();
        extras.putInt(Bridge.EXTRA_LOCKED_INDEX, index);
        extras.putInt(Bridge.EXTRA_LOCKED_MAX, max);
        writeAsync(Bridge.METHOD_SET_LOCKED, locked ? "1" : "0", extras, optimistic);
    }

    public static void setEnabledAsync(boolean enabled) {
        VolumeState current = sState;
        VolumeState optimistic = current.withEnabled(enabled);
        writeAsync(Bridge.METHOD_SET_ENABLED, enabled ? "1" : "0", null, optimistic);
    }

    private static void markHookedOnce(Context app) {
        final String tag = sProcessTag;
        if (tag == null || sHookedMarked) return;
        sHookedMarked = true;
        EXECUTOR.execute(() -> {
            try {
                Bundle result = app.getContentResolver().call(
                        Bridge.STATE_URI, Bridge.METHOD_MARK_HOOKED, tag, null);
                if (result == null) {
                    throw new IllegalStateException("mark_hooked returned null");
                }
                sMarkAttempts.set(0);
            } catch (Throwable ignored) {
                sHookedMarked = false;
                // Very early in boot the provider process may still be starting. Without a retry
                // the module keeps working while the app forever reports "未连接". Keep retrying
                // for a few minutes, but don't spin indefinitely.
                if (sMarkAttempts.incrementAndGet() <= 120) {
                    Handler h = sMainHandler;
                    if (h != null) {
                        h.postDelayed(() -> markHookedOnce(app), 2000L);
                    }
                }
            }
        });
    }

    private static void publish(VolumeState next) {
        VolumeState old = sState;
        sState = next;
        if (old != null && old.rev == next.rev && old.enabled == next.enabled
                && old.locked == next.locked && old.lockedIndex == next.lockedIndex
                && old.lockedMax == next.lockedMax && old.hookedSystemUi == next.hookedSystemUi
                && old.hookedSystem == next.hookedSystem && old.appVolumes.equals(next.appVolumes)) {
            return;
        }
        Handler h = sMainHandler;
        if (h == null) return;
        h.post(() -> {
            for (Listener listener : new ArrayList<>(LISTENERS)) {
                try {
                    listener.onStateChanged(sState);
                } catch (Throwable ignored) {
                }
            }
        });
    }
}
