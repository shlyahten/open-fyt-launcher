#!/system/bin/sh
# Универсальное удаление Launcher9 (com.android.launcher9) для ГУ FYT.
# Чтобы удалить: скопируйте содержимое папки uninstall_lsec_updatesh/
# в папку lsec_updatesh/ на FAT32-флешке рядом с файлами lsec*update.

SCRIPT_DIR="$(cd "$(dirname "$0")" 2>/dev/null && pwd)"
LOG="$SCRIPT_DIR/uninstall_launcher9.log"
log() {
    echo "[$(date '+%Y-%m-%d %H:%M:%S')] $1" | tee -a "$LOG"
}

log "=== Launcher9 universal FYT uninstaller ==="

for BASE in /oem /system; do
    if [ -d "$BASE/priv-app/Launcher9" ] || [ -f "$BASE/etc/permissions/privapp-permissions-com.android.launcher9.xml" ]; then
        mount -o rw,remount "$BASE" 2>/dev/null || true
        if [ "$BASE" = "/system" ]; then
            mount -o rw,remount / 2>/dev/null || true
        fi
        rm -rf "$BASE/priv-app/Launcher9"
        rm -f "$BASE/etc/permissions/privapp-permissions-com.android.launcher9.xml"
        log "Удалено из $BASE"
    fi
done

# Чистим данные/кэш только для Launcher9 (штатный com.android.launcher8 не затрагивается)
rm -rf /data/data/com.android.launcher9 /data/user/0/com.android.launcher9 2>/dev/null || true
rm -rf /data/dalvik-cache/*/*Launcher9* /data/dalvik-cache/*/*launcher9* 2>/dev/null || true

# Возвращаем whitelist сервисов на штатный лаунчер
setprop persist.lsec.launcher com.android.launcher8 2>/dev/null || true

sync
log "OK: Launcher9 удалён. После перезагрузки система вернётся к штатному лаунчеру."
exit 0
