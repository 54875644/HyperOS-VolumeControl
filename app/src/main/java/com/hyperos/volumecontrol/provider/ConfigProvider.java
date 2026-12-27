package com.hyperos.volumecontrol.provider;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.Process;

import com.hyperos.volumecontrol.data.ConfigStore;
import com.hyperos.volumecontrol.shared.Bridge;
import com.hyperos.volumecontrol.shared.VolumeState;

/** Restricted configuration bridge; only the module itself, SystemUI and system_server may call it. */
public final class ConfigProvider extends ContentProvider {
    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        Context context = getContext();
        if (context == null || !isAllowedCaller(context)) {
            return null;
        }
        ConfigStore store = ConfigStore.get(context);
        markCallerIfNeeded(context, store);
        if (Bridge.METHOD_GET_STATE.equals(method)) {
            return store.snapshot().toBundle();
        }
        if (Bridge.METHOD_SET_ENABLED.equals(method)) {
            boolean enabled = "1".equals(arg);
            VolumeState state = store.setEnabled(enabled);
            notifyState(context);
            return state.toBundle();
        }
        if (Bridge.METHOD_SET_LOCKED.equals(method)) {
            boolean locked = "1".equals(arg);
            int index = extras == null ? 0 : extras.getInt(Bridge.EXTRA_LOCKED_INDEX, 0);
            int max = extras == null ? 0 : extras.getInt(Bridge.EXTRA_LOCKED_MAX, 0);
            VolumeState state = store.setLocked(locked, index, max);
            notifyState(context);
            return state.toBundle();
        }
        if (Bridge.METHOD_SET_APP_VOLUME.equals(method)) {
            float volume = extras == null ? 1f : extras.getFloat(Bridge.EXTRA_VOLUME, 1f);
            VolumeState state = store.setAppVolume(arg, volume);
            notifyState(context);
            return state.toBundle();
        }
        if (Bridge.METHOD_MARK_HOOKED.equals(method)) {
            boolean systemUi = Bridge.TAG_SYSTEMUI.equals(arg);
            VolumeState state = store.markHooked(systemUi);
            notifyState(context);
            return state.toBundle();
        }
        return null;
    }

    /**
     * Belt-and-suspenders notification: ConfigStore already notifies on every write, but doing
     * it here as well guarantees both SystemUI and system_server observers refresh even if a
     * write path is added later without going through the store helper.
     */
    private static void notifyState(Context context) {
        try {
            context.getContentResolver().notifyChange(Bridge.STATE_URI, null);
        } catch (Throwable ignored) {
        }
    }

    private static void markCallerIfNeeded(Context context, ConfigStore store) {
        int uid = Binder.getCallingUid();
        if (uid == Process.myUid()) return;
        if (uid == Process.SYSTEM_UID) {
            store.markHookedQuiet(false);
            return;
        }
        try {
            String[] packages = context.getPackageManager().getPackagesForUid(uid);
            if (packages == null) return;
            for (String pkg : packages) {
                if ("com.android.systemui".equals(pkg)) {
                    store.markHookedQuiet(true);
                    return;
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static boolean isAllowedCaller(Context context) {
        int uid = Binder.getCallingUid();
        if (uid == Process.myUid() || uid == Process.ROOT_UID || uid == Process.SYSTEM_UID) {
            return true;
        }
        try {
            String[] packages = context.getPackageManager().getPackagesForUid(uid);
            if (packages == null) return false;
            for (String pkg : packages) {
                if ("com.android.systemui".equals(pkg) || "android".equals(pkg)) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        return null;
    }

    @Override
    public String getType(Uri uri) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        return 0;
    }
}