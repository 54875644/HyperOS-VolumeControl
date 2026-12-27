package com.hyperos.volumecontrol.shared;

import android.os.Bundle;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/** Immutable snapshot of module configuration exposed to hooked processes. */
public final class VolumeState {
    public final boolean enabled;
    public final boolean locked;
    public final int lockedIndex;
    public final int lockedMax;
    public final long hookedSystemUi;
    public final long hookedSystem;
    public final long rev;
    public final Map<String, Float> appVolumes;

    // Until the provider has answered, do not alter the system UI or lock any stream. This keeps
    // a missing/failed configuration bridge from accidentally intercepting the volume panel.
    public static final VolumeState DEFAULT = new VolumeState(
            false, false, 0, 0, 0L, 0L, 0L, Collections.emptyMap());

    public VolumeState(boolean enabled, boolean locked, int lockedIndex, int lockedMax,
                       long hookedSystemUi, long hookedSystem, long rev,
                       Map<String, Float> appVolumes) {
        this.enabled = enabled;
        this.locked = locked;
        this.lockedIndex = lockedIndex;
        this.lockedMax = lockedMax;
        this.hookedSystemUi = hookedSystemUi;
        this.hookedSystem = hookedSystem;
        this.rev = rev;
        this.appVolumes = Collections.unmodifiableMap(new HashMap<>(appVolumes));
    }

    public VolumeState withLocked(boolean locked, int index, int max) {
        return new VolumeState(enabled, locked, index, max, hookedSystemUi, hookedSystem, rev + 1, appVolumes);
    }

    public VolumeState withAppVolume(String pkg, float volume) {
        Map<String, Float> copy = new HashMap<>(appVolumes);
        copy.put(pkg, volume);
        return new VolumeState(enabled, locked, lockedIndex, lockedMax, hookedSystemUi, hookedSystem, rev + 1, copy);
    }

    public VolumeState withEnabled(boolean enabled) {
        boolean nextLocked = enabled && locked;
        return new VolumeState(enabled, nextLocked, lockedIndex, lockedMax, hookedSystemUi, hookedSystem, rev + 1, appVolumes);
    }

    public VolumeState withHooked(boolean systemUi, long time) {
        return new VolumeState(enabled, locked, lockedIndex, lockedMax,
                systemUi ? time : hookedSystemUi, systemUi ? hookedSystem : time,
                rev + 1, appVolumes);
    }

    public Bundle toBundle() {
        Bundle out = new Bundle();
        out.putBoolean("enabled", enabled);
        out.putBoolean("locked", locked);
        out.putInt("locked_index", lockedIndex);
        out.putInt("locked_max", lockedMax);
        out.putLong("hooked_systemui", hookedSystemUi);
        out.putLong("hooked_system", hookedSystem);
        out.putLong("rev", rev);
        Bundle volumes = new Bundle();
        for (Map.Entry<String, Float> e : appVolumes.entrySet()) {
            volumes.putFloat(e.getKey(), e.getValue());
        }
        out.putBundle("app_volumes", volumes);
        return out;
    }

    public static VolumeState fromBundle(Bundle in) {
        if (in == null) return DEFAULT;
        Map<String, Float> volumes = new HashMap<>();
        Bundle b = in.getBundle("app_volumes");
        if (b != null) {
            for (String key : b.keySet()) {
                try {
                    volumes.put(key, b.getFloat(key, 1f));
                } catch (Throwable ignored) {
                }
            }
        }
        return new VolumeState(
                in.getBoolean("enabled", true),
                in.getBoolean("locked", false),
                in.getInt("locked_index", 0),
                in.getInt("locked_max", 0),
                in.getLong("hooked_systemui", 0L),
                in.getLong("hooked_system", 0L),
                in.getLong("rev", 0L),
                volumes);
    }
}