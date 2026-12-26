# LSPosed entry point is instantiated reflectively by the framework.
-keep class com.hyperos.volumecontrol.xposed.** { *; }

# ContentProvider / Activities declared in AndroidManifest.xml.
-keep class com.hyperos.volumecontrol.provider.** { *; }
-keep class com.hyperos.volumecontrol.MainActivity { *; }
-keep class com.hyperos.volumecontrol.AboutActivity { *; }

# libxposed API is provided by the framework at runtime.
-dontwarn io.github.libxposed.**
-dontwarn androidx.recyclerview.**
