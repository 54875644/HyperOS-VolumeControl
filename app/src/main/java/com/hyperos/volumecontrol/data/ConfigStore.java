package com.hyperos.volumecontrol.data;

import android.content.Context;
import android.content.SharedPreferences;

import com.hyperos.volumecontrol.shared.Bridge;
import com.hyperos.volumecontrol.shared.VolumeState;

import java.util.HashMap;
import java.util.Map;

/** Single source of truth for module settings, stored in the module app's private prefs. */
public final class ConfigStore {
    private static final String PREFS = "volume_control_config";
    private static final String K_ENABLED = "enabled";
    private static final String K_LOCKED = "locked";
    private static final String K_LOCKED_INDEX = "locked_index";
    private static final String K_LOCKED_MAX = "locked_max";
    private static final String K_HOOKED_SYSTEMUI = "hooked_systemui";
    private static final String K_HOOKED_SYSTEM = "hooked_system";
    private static final String K_REV = "rev";
    private static final String K_APP_PREFIX = "app_vol_";

    private static volatile ConfigStore instance;

    private final Context appContext;
    private final SharedPreferences prefs;

    private ConfigStore(Context context) {
        this.appContext = context.getApplicationContext();
        this.prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static ConfigStore get(Context context) {
        ConfigStore local = instance;
        if (local == null) {
            synchronized (ConfigStore.class) {
                local = instance;
                if (local == null) {
                    local = new ConfigStore(context);
                    instance = local;
                }
            }
        }
        return local;
    }

    public synchronized VolumeState snapshot() {
        Map<String, Float> volumes = new HashMap<>();
        for (Map.Entry<String, ?> entry : prefs.getAll().entrySet()) {
            String key = entry.getKey();
            if (key.startsWith(K_APP_PREFIX) && entry.getValue() instanceof Float) {
                volumes.put(key.substring(K_APP_PREFIX.length()), (Float) entry.getValue());
            }
        }
        return new VolumeState(
                prefs.getBoolean(K_ENABLED, true),
                prefs.getBoolean(K_LOCKED, false),
                prefs.getInt(K_LOCKED_INDEX, 0),
                prefs.getInt(K_LOCKED_MAX, 0),
                prefs.getLong(K_HOOKED_SYSTEMUI, 0L),
                prefs.getLong(K_HOOKED_SYSTEM, 0L),
                prefs.getLong(K_REV, 0L),
                volumes);
    }

    public synchronized VolumeState setEnabled(boolean enabled) {
        SharedPreferences.Editor e = prefs.edit().putBoolean(K_ENABLED, enabled);
        if (!enabled) {
            e.putBoolean(K_LOCKED, false);
        }
        e.putLong(K_REV, prefs.getLong(K_REV, 0L) + 1).apply();
        notifyChanged();
        return snapshot();
    }

    public synchronized VolumeState setLocked(boolean locked, int index, int max) {
        SharedPreferences.Editor e = prefs.edit()
                .putBoolean(K_LOCKED, locked)
                .putInt(K_LOCKED_INDEX, Math.max(0, index))
                .putInt(K_LOCKED_MAX, Math.max(0, max))
                .putLong(K_REV, prefs.getLong(K_REV, 0L) + 1);
        e.apply();
        notifyChanged();
        return snapshot();
    }

    public synchronized VolumeState setAppVolume(String pkg, float volume) {
        if (pkg == null || pkg.isEmpty()) return snapshot();
        float clamped = Math.max(0f, Math.min(1f, volume));
        prefs.edit()
                .putFloat(K_APP_PREFIX + pkg, clamped)
                .putLong(K_REV, prefs.getLong(K_REV, 0L) + 1)
                .apply();
        notifyChanged();
        return snapshot();
    }

    public synchronized VolumeState markHooked(boolean systemUi) {
        String key = systemUi ? K_HOOKED_SYSTEMUI : K_HOOKED_SYSTEM;
        prefs.edit().putLong(key, System.currentTimeMillis()).apply();
        notifyChanged();
        return snapshot();
    }

    /**
     * Mark a caller as connected without notifying observers. Successful SystemUI/system_server
     * reads through the provider are themselves proof that the module is injected, and this
     * avoids a notify -> get_state -> notify loop.
     */
    public synchronized void markHookedQuiet(boolean systemUi) {
        String key = systemUi ? K_HOOKED_SYSTEMUI : K_HOOKED_SYSTEM;
        if (prefs.getLong(key, 0L) == 0L) {
            prefs.edit().putLong(key, System.currentTimeMillis()).apply();
        }
    }

    public boolean isEnabled() {
        return prefs.getBoolean(K_ENABLED, true);
    }

    public boolean isLocked() {
        return prefs.getBoolean(K_LOCKED, false);
    }

    public Float getAppVolume(String pkg) {
        String key = K_APP_PREFIX + pkg;
        if (!prefs.contains(key)) return null;
        try {
            return prefs.getFloat(key, 1f);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private void notifyChanged() {
        try {
            appContext.getContentResolver().notifyChange(Bridge.STATE_URI, null);
        } catch (Throwable ignored) {
        }
    }
}