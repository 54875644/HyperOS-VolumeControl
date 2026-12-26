package com.hyperos.volumecontrol.shared;

import android.net.Uri;

/** Contract shared by the module app, SystemUI and system_server. */
public final class Bridge {
    private Bridge() {
    }

    public static final String AUTHORITY = "com.hyperos.volumecontrol.provider";
    public static final Uri STATE_URI = Uri.parse("content://" + AUTHORITY + "/state");

    public static final String METHOD_GET_STATE = "get_state";
    public static final String METHOD_SET_ENABLED = "set_enabled";
    public static final String METHOD_SET_LOCKED = "set_locked";
    public static final String METHOD_SET_APP_VOLUME = "set_app_volume";
    public static final String METHOD_MARK_HOOKED = "mark_hooked";

    public static final String TAG_SYSTEMUI = "systemui";
    public static final String TAG_SYSTEM = "system";

    public static final String EXTRA_LOCKED_INDEX = "locked_index";
    public static final String EXTRA_LOCKED_MAX = "locked_max";
    public static final String EXTRA_VOLUME = "volume";
}