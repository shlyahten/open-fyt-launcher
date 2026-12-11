# Keep AIDL stubs and controllers used via reflection
-keep class com.syu.ipc.** { *; }
-keep class com.android.launcher9.MpipController { *; }
-dontwarn org.jetbrains.annotations.**
