# Keep AIDL stubs and controllers used via reflection
-keep class com.syu.ipc.** { *; }

# На прошивке UIS7862A com.syu.ipc.* берутся из framework.jar (boot classpath).
# Реализации колбэка обязаны сохранить имя update(int, int[], float[], String[]),
# иначе Binder-поток получит AbstractMethodError.
-keepclassmembers class * extends com.syu.ipc.IModuleCallback$Stub {
    public void update(int, int[], float[], java.lang.String[]);
}
-keepclassmembers class * implements com.syu.ipc.IModuleCallback {
    public void update(int, int[], float[], java.lang.String[]);
}

# Keep all components declared in AndroidManifest.xml
-keep class com.android.launcher9.App { *; }
-keep class com.android.launcher9.LauncherActivity { *; }
-keep class com.android.launcher9.SettingsActivity { *; }
-keep class com.android.launcher9.MusicReceiverService { *; }
-keep class com.android.launcher9.LauncherNotificationListener { *; }
-keep class com.android.launcher9.PipCommandReceiver { *; }
-keep class com.android.launcher9.BootReceiver { *; }

# Keep AIDL client controllers (critical for com.syu.ms communication)
-keep class com.android.launcher9.FytModuleClient { *; }
-keep class com.android.launcher9.MpipController { *; }
-keep class com.android.launcher9.RadioController { *; }
-keep class com.android.launcher9.BtController { *; }
-keep class com.android.launcher9.SoundController { *; }
-keep class com.android.launcher9.SourceController { *; }
-keep class android.app.ActivityManager {
    android.app.IActivityManager getService();
    boolean setPinnedStackVisible(boolean);
    boolean getPinnedStackVisible();
}
-keep class android.app.IActivityManager {
    boolean setPipVisibility(boolean);
}
-keep class android.os.SystemProperties {
    static java.lang.String get(java.lang.String, java.lang.String);
    static void set(java.lang.String, java.lang.String);
}

# Keep ViewBinding-generated classes
-keep class com.android.launcher9.databinding.** { *; }

# Keep BroadcastReceiver public constructors (instantiated by system)
-keep public class * extends android.content.BroadcastReceiver {
    public <init>();
}

# ServiceConnection callbacks are invoked by the framework, not by name/reflection.
# Kotlin 2.x names these anonymous classes $connection$1, so keep by interface, not by $1.
-keepclassmembers class * implements android.content.ServiceConnection {
    public void onServiceConnected(android.content.ComponentName, android.os.IBinder);
    public void onServiceDisconnected(android.content.ComponentName);
}

# Keep coroutines and kotlin reflections used by launcher
-keep class kotlinx.coroutines.** { *; }

# Keep native methods if any
-keepclasseswithmembers class * {
    native <methods>;
}

# Keep enum values
-keep class * extends java.lang.Enum {
    **[] $VALUES;
    public *;
}

# Suppress warnings for annotations
-dontwarn org.jetbrains.annotations.**
-dontwarn androidx.**
