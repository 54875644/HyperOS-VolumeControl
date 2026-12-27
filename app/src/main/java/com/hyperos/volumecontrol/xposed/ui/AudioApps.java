package com.hyperos.volumecontrol.xposed.ui;

import android.app.ActivityManager;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.drawable.Drawable;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.AudioPlaybackConfiguration;

import com.hyperos.volumecontrol.xposed.MiuiVolumeHooks;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Reads the system's native per-app playback list and calls AudioManager's player-volume API. */
public final class AudioApps {
    public static final class AppEntry {
        public final String pkg;
        public final String label;
        public final Drawable icon;
        public final List<AudioPlaybackConfiguration> configs;
        public boolean foreground;

        AppEntry(String pkg, String label, Drawable icon, List<AudioPlaybackConfiguration> configs) {
            this.pkg = pkg;
            this.label = label;
            this.icon = icon;
            this.configs = configs;
        }
    }

    private static Method sGetClientUid;
    private static Method sGetPlayerState;
    private static Method sGetPlayerId;
    private static boolean sConfigMethodsResolved;
    private static Method sGetPlayerVolume;
    private static Method sSetPlayerVolume;
    private static boolean sPlayerMethodsResolved;
    private static boolean sWriteFailureLogged;

    private AudioApps() {
    }

    public static List<AppEntry> load(Context context, List<AudioPlaybackConfiguration> input) {
        List<AppEntry> out = new ArrayList<>();
        if (context == null || input == null || input.isEmpty()) return out;
        resolveConfigMethods();
        PackageManager pm = context.getPackageManager();
        Map<String, List<AudioPlaybackConfiguration>> grouped = new LinkedHashMap<>();
        Map<String, Integer> uidByPkg = new LinkedHashMap<>();
        for (AudioPlaybackConfiguration config : input) {
            if (config == null) continue;
            try {
                int uid = clientUid(config);
                if (uid < 10000) continue;
                String pkg = pm.getNameForUid(uid);
                if (pkg == null || pkg.isEmpty()) continue;
                if ("com.miui.miwallpaper".equals(pkg)) continue;
                if ("com.android.systemui".equals(pkg)) continue;
                if (state(config) != 2) continue; // PLAYBACK_STATE_STARTED
                AudioAttributes attrs = config.getAudioAttributes();
                if (attrs == null) continue;
                boolean media = attrs.getUsage() == AudioAttributes.USAGE_MEDIA
                        || attrs.getVolumeControlStream() == AudioManager.STREAM_MUSIC;
                if (!media) continue;
                List<AudioPlaybackConfiguration> list = grouped.get(pkg);
                if (list == null) {
                    list = new ArrayList<>();
                    grouped.put(pkg, list);
                    uidByPkg.put(pkg, uid);
                }
                if (!list.contains(config)) list.add(config);
            } catch (Throwable ignored) {
            }
        }
        String foreground = foregroundPackage(context);
        for (Map.Entry<String, List<AudioPlaybackConfiguration>> e : grouped.entrySet()) {
            String pkg = e.getKey();
            String label = pkg;
            Drawable icon = null;
            try {
                ApplicationInfo info = pm.getApplicationInfo(pkg, 0);
                CharSequence cs = pm.getApplicationLabel(info);
                if (cs != null) label = cs.toString();
                icon = pm.getApplicationIcon(pkg);
            } catch (Throwable ignored) {
            }
            AppEntry entry = new AppEntry(pkg, label, icon, e.getValue());
            entry.foreground = pkg.equals(foreground);
            out.add(entry);
        }
        // Fallback for panels opened from a non-foreground context (boot, lock screen): treat the
        // first actively playing app as the foreground one so the extra column still appears.
        boolean hasForeground = false;
        for (AppEntry entry : out) {
            if (entry.foreground) {
                hasForeground = true;
                break;
            }
        }
        if (!hasForeground && !out.isEmpty()) {
            out.get(0).foreground = true;
        }
        // Stable sort: foreground app first, then by label.
        Collections.sort(out, (a, b) -> {
            if (a.foreground != b.foreground) return a.foreground ? -1 : 1;
            return a.label.compareToIgnoreCase(b.label);
        });
        return out;
    }

    public static String foregroundPackage(Context context) {
        try {
            ActivityManager am = (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
            if (am == null) return null;
            List<ActivityManager.RunningTaskInfo> tasks = am.getRunningTasks(1);
            if (tasks != null && !tasks.isEmpty() && tasks.get(0).topActivity != null) {
                return tasks.get(0).topActivity.getPackageName();
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    public static float readVolume(AudioManager am, String pkg, Float stored) {
        if (am != null) {
            resolvePlayerMethods();
            if (sGetPlayerVolume != null) {
                try {
                    Object result = sGetPlayerVolume.invoke(am, pkg);
                    if (result instanceof Number) {
                        float value = ((Number) result).floatValue();
                        if (!Float.isNaN(value) && value >= 0f) return clamp(value);
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        // Some device branches do not implement getPlayerVolume for every player. Only then
        // fall back to the last value the user applied through this module.
        if (stored != null) return clamp(stored);
        return 1f;
    }

    public static void writeVolume(AudioManager am, List<AudioPlaybackConfiguration> configs, float volume) {
        if (am == null || configs == null || configs.isEmpty()) return;
        resolvePlayerMethods();
        if (sSetPlayerVolume == null) return;
        float value = clamp(volume);
        for (AudioPlaybackConfiguration config : configs) {
            try {
                sSetPlayerVolume.invoke(am, config, value);
            } catch (Throwable t) {
                if (!sWriteFailureLogged) {
                    sWriteFailureLogged = true;
                    MiuiVolumeHooks.logWarning("AudioManager.setPlayerVolume failed: " + t);
                }
            }
        }
    }

    private static float clamp(float value) {
        if (Float.isNaN(value)) return 1f;
        return Math.max(0f, Math.min(1f, value));
    }

    private static void resolvePlayerMethods() {
        if (sPlayerMethodsResolved) return;
        sPlayerMethodsResolved = true;
        try {
            Class<?> cls = AudioManager.class;
            // HyperOS adds these two native app-level volume methods to its AudioManager. The
            // stock sound-assistant panel (音质音效 / playervolume) uses the very same methods.
            sGetPlayerVolume = cls.getMethod("getPlayerVolume", String.class);
            sSetPlayerVolume = cls.getMethod("setPlayerVolume", AudioPlaybackConfiguration.class, float.class);
            try {
                sGetPlayerVolume.setAccessible(true);
                sSetPlayerVolume.setAccessible(true);
            } catch (Throwable ignored) {
            }
            MiuiVolumeHooks.logInfo("AudioManager.getPlayerVolume/setPlayerVolume resolved");
        } catch (Throwable t) {
            MiuiVolumeHooks.logWarning("AudioManager player-volume API not found: " + t);
        }
    }

    private static void resolveConfigMethods() {
        if (sConfigMethodsResolved) return;
        sConfigMethodsResolved = true;
        Class<?> cls = AudioPlaybackConfiguration.class;
        try {
            sGetClientUid = cls.getDeclaredMethod("getClientUid");
            sGetClientUid.setAccessible(true);
        } catch (Throwable ignored) {
            try {
                sGetClientUid = cls.getMethod("getClientUid");
            } catch (Throwable ignored2) {
            }
        }
        try {
            sGetPlayerState = cls.getDeclaredMethod("getPlayerState");
            sGetPlayerState.setAccessible(true);
        } catch (Throwable ignored) {
            try {
                sGetPlayerState = cls.getMethod("getPlayerState");
            } catch (Throwable ignored2) {
            }
        }
        try {
            sGetPlayerId = cls.getDeclaredMethod("getPlayerId");
            sGetPlayerId.setAccessible(true);
        } catch (Throwable ignored) {
            try {
                sGetPlayerId = cls.getMethod("getPlayerId");
            } catch (Throwable ignored2) {
            }
        }
    }

    public static int playerId(AudioPlaybackConfiguration config) {
        resolveConfigMethods();
        if (sGetPlayerId != null) {
            try {
                Object v = sGetPlayerId.invoke(config);
                if (v instanceof Number) return ((Number) v).intValue();
            } catch (Throwable ignored) {
            }
        }
        return System.identityHashCode(config);
    }

    private static int clientUid(AudioPlaybackConfiguration config) throws Exception {
        if (sGetClientUid == null) return -1;
        Object v = sGetClientUid.invoke(config);
        return v instanceof Number ? ((Number) v).intValue() : -1;
    }

    private static int state(AudioPlaybackConfiguration config) throws Exception {
        if (sGetPlayerState == null) return -1;
        Object v = sGetPlayerState.invoke(config);
        return v instanceof Number ? ((Number) v).intValue() : -1;
    }
}
