package com.hyperos.volumecontrol.xposed;

import android.util.Log;

import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface.PackageLoadedParam;
import io.github.libxposed.api.XposedModuleInterface.SystemServerStartingParam;

/** LSPosed API 102 entry point (see META-INF/xposed/java_init.list). */
public final class VolumeControlModule extends XposedModule {
    private static final String TAG = "VolumeControl";

    public VolumeControlModule() {
    }

    @Override
    public void onPackageLoaded(PackageLoadedParam param) {
        String pkg = param.getPackageName();
        ClassLoader cl = param.getDefaultClassLoader();
        try {
            if ("com.android.systemui".equals(pkg)) {
                SystemUiHooks.install(this, cl);
            }
        } catch (Throwable t) {
            log(Log.ERROR, TAG, "Failed to install hooks for " + pkg, t);
        }
    }

    @Override
    public void onSystemServerStarting(SystemServerStartingParam param) {
        try {
            SystemServerHooks.install(this, param.getClassLoader());
        } catch (Throwable t) {
            log(Log.ERROR, TAG, "Failed to install system_server hooks", t);
        }
    }
}