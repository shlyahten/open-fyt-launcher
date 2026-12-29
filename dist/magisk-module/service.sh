#!/system/bin/sh
# Keep FYT service whitelist pointed at Launcher9 after boot.
setprop persist.lsec.launcher com.android.launcher9 2>/dev/null || true
