# Magisk customize.sh for Launcher9 (open-fyt-launcher)
SKIPUNZIP=0

set_perm_recursive "$MODPATH/system/priv-app/Launcher9" 0 0 0755 0644
set_perm "$MODPATH/system/etc/permissions/privapp-permissions-com.android.launcher9.xml" 0 0 0644
set_perm "$MODPATH/service.sh" 0 0 0755
ui_print "- Launcher9 installed into system/priv-app/Launcher9"
ui_print "- Stock com.android.launcher8 is kept intact"
