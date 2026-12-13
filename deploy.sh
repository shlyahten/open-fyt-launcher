#!/usr/bin/env bash
# deploy.sh — однокомандная сборка и установка Launcher9 на ГУ (Этап 13.2).
# Использование: ./deploy.sh [serial] [debug|release|--build-only]   (по умолчанию 10.8.0.3:5555 debug)
set -euo pipefail

cd "$(dirname "$0")"

SERIAL="${1:-10.8.0.3:5555}"
BUILD="${2:-debug}"
case "$BUILD" in
  debug)   APK="app/build/outputs/apk/debug/app-debug.apk"   ; TASK="assembleDebug" ;;
  release) APK="app/build/outputs/apk/release/app-release.apk"; TASK="assembleRelease" ;;
  --build-only)
    echo "==> Режим только сборки (без установки)"
    export GRADLE_USER_HOME=/mnt/hdd/android-projects/.gradle-cache
    bash gradlew assembleDebug assembleRelease --no-daemon
    echo "==> Готово (только сборка)"
    exit 0
    ;;
  *) echo "Неверная сборка: $BUILD (используйте debug|release|--build-only)" >&2; exit 1 ;;
esac

export GRADLE_USER_HOME=/mnt/hdd/android-projects/.gradle-cache

echo "==> Сборка $TASK"
bash gradlew "$TASK" --no-daemon

if [ ! -f "$APK" ]; then
    echo "ОШИБКА: APK не найден: $APK" >&2
    exit 1
fi

echo "==> Подключение к ГУ $SERIAL"
adb connect "$SERIAL" >/dev/null 2>&1 || true
if ! adb -s "$SERIAL" get-state >/dev/null 2>&1; then
    echo "ОШИБКА: устройство $SERIAL недоступно (adb disconnect / сон ГУ?)" >&2
    exit 1
fi

echo "==> Установка $APK ($BUILD)"
adb -s "$SERIAL" install -r "$APK"

# При релизной сборке также обновляем APK в Magisk-модуле на устройстве,
# чтобы изменения сохранялись после перезагрузки и сброса /data/app.
if [ "$BUILD" = "release" ]; then
    MAGISK_APK_PATH="/data/adb/modules/teyes_launcher9/system/priv-app/Launcher9/Launcher9.apk"
    echo "==> Обновление Magisk-модуля: $MAGISK_APK_PATH"
    adb -s "$SERIAL" push "$APK" /data/local/tmp/Launcher9.apk
    adb -s "$SERIAL" shell su -c "cp /data/local/tmp/Launcher9.apk $MAGISK_APK_PATH && chmod 644 $MAGISK_APK_PATH && rm /data/local/tmp/Launcher9.apk"
    echo "==> Magisk-модуль обновлён"
fi

# Вендорский ActiveServices.lsecStartAllow() (UNISOC/Teyes) запрещает
# bind/start-service пакетам com.android.launcher*, кроме launcher3 и пакета
# из persist.lsec.launcher / ro.fyt.launcher. Без этой строки не поднимаются
# NotificationListenerService и MusicReceiverService (app=null в dumpsys).
echo "==> Вендорский whitelist лаунчера (persist.lsec.launcher)"
adb -s "$SERIAL" shell su -c "setprop persist.lsec.launcher com.android.launcher9" || true
adb -s "$SERIAL" shell getprop persist.lsec.launcher || true

echo "==> Возврат HOME -> com.android.launcher9"
adb -s "$SERIAL" shell cmd package set-home-activity com.android.launcher9/.LauncherActivity
adb -s "$SERIAL" shell input keyevent KEYCODE_HOME

echo "==> Текущий HOME и память"
adb -s "$SERIAL" shell cmd package resolve-activity -a android.intent.action.MAIN \
    -c android.intent.category.HOME | grep -E "packageName|name" || true
adb -s "$SERIAL" shell dumpsys meminfo com.android.launcher9 2>/dev/null \
    | grep -E "TOTAL PSS|TOTAL RSS" || true

echo "==> Готово ($BUILD)"
