#!/system/bin/sh
# Универсальный установщик Launcher9 (com.android.launcher9) для ГУ FYT
# UIS7862 (lsec6315update) / UIS8581A, SC9863 (lsec6316update) /
# SC9853i (lsec6521update) / SP7731E, UIS8141E (lsec6523update).
# ВАЖНО: штатный com.android.launcher8 НЕ удаляется (безопасный откат сохраняется).

SCRIPT_DIR="$(cd "$(dirname "$0")" 2>/dev/null && pwd)"
if [ ! -f "$SCRIPT_DIR/Launcher9/Launcher9.apk" ]; then
    for CAND in /storage/sdcard1/lsec_updatesh /storage/usbotg/lsec_updatesh /mnt/media_rw/*/lsec_updatesh; do
        if [ -f "$CAND/Launcher9/Launcher9.apk" ]; then
            SCRIPT_DIR="$CAND"
            break
        fi
    done
fi

LOG="$SCRIPT_DIR/install_launcher9.log"
log() {
    echo "[$(date '+%Y-%m-%d %H:%M:%S')] $1" | tee -a "$LOG"
}

log "=== Launcher9 universal FYT installer ==="
log "SCRIPT_DIR=$SCRIPT_DIR"
log "Hardware: $(getprop ro.hardware 2>/dev/null) / $(getprop ro.board.platform 2>/dev/null) / SDK $(getprop ro.build.version.sdk 2>/dev/null)"

APK_SRC="$SCRIPT_DIR/Launcher9/Launcher9.apk"
PERM_SRC="$SCRIPT_DIR/permissions/privapp-permissions-com.android.launcher9.xml"

if [ ! -f "$APK_SRC" ]; then
    log "ERROR: Не найден $APK_SRC"
    exit 1
fi
if [ ! -f "$PERM_SRC" ]; then
    log "ERROR: Не найден $PERM_SRC"
    exit 1
fi

# Выбираем раздел установки: /oem (штатный на FYT) или /system (fallback).
TARGET_BASE=""
if [ -d /oem/priv-app ]; then
    mount -o rw,remount /oem 2>/dev/null || true
    if [ -w /oem/priv-app ]; then
        TARGET_BASE="/oem"
    fi
fi
if [ -z "$TARGET_BASE" ]; then
    mount -o rw,remount /system 2>/dev/null || mount -o rw,remount / 2>/dev/null || true
    if [ -w /system/priv-app ]; then
        TARGET_BASE="/system"
    fi
fi
if [ -z "$TARGET_BASE" ]; then
    log "ERROR: Ни /oem/priv-app, ни /system/priv-app не доступны для записи"
    exit 1
fi

log "Целевой раздел: $TARGET_BASE"

# Копируем APK в priv-app/Launcher9/
mkdir -p "$TARGET_BASE/priv-app/Launcher9"
cp -f "$APK_SRC" "$TARGET_BASE/priv-app/Launcher9/Launcher9.apk"
chown -R 0:0 "$TARGET_BASE/priv-app/Launcher9"
chmod 755 "$TARGET_BASE/priv-app/Launcher9"
chmod 644 "$TARGET_BASE/priv-app/Launcher9/Launcher9.apk"

# Копируем белый список привилегированных разрешений
mkdir -p "$TARGET_BASE/etc/permissions"
cp -f "$PERM_SRC" "$TARGET_BASE/etc/permissions/privapp-permissions-com.android.launcher9.xml"
chown 0:0 "$TARGET_BASE/etc/permissions/privapp-permissions-com.android.launcher9.xml"
chmod 644 "$TARGET_BASE/etc/permissions/privapp-permissions-com.android.launcher9.xml"

# Чистим старый odex/dalvik-кэш только для Launcher9
rm -rf /data/dalvik-cache/*/*Launcher9* /data/dalvik-cache/*/*launcher9* 2>/dev/null || true

# Вендорский whitelist сервисов (ActiveServices.lsecStartAllow)
setprop persist.lsec.launcher com.android.launcher9 2>/dev/null || true

sync
log "OK: Launcher9 установлен в $TARGET_BASE/priv-app/Launcher9/"
log "Please wait green text, then remove USB drive after 5 seconds."
exit 0
