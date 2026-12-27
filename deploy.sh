#!/usr/bin/env bash
# deploy.sh — однокомандная сборка и установка Launcher9 на ГУ (Этап 13.2).
# Использование: ./deploy.sh [serial] [debug|release|--build-only] [--offline]
#   (по умолчанию 10.8.0.3:5555 debug)
set -euo pipefail

cd "$(dirname "$0")"

SERIAL="${1:-10.8.0.3:5555}"
BUILD="${2:-debug}"
OFFLINE_FLAG=""
if [ "${3:-}" = "--offline" ]; then
    OFFLINE_FLAG="--offline"
fi

# CM4 имеет 3.7 ГБ RAM: переопределяем -Xmx4096m из gradle.properties, чтобы демон не уходил в swap.
GRADLE_JVMARGS="${GRADLE_JVMARGS:--Xmx2048m -XX:+HeapDumpOnOutOfMemoryError -Dfile.encoding=UTF-8}"
export GRADLE_USER_HOME="${GRADLE_USER_HOME:-/mnt/hdd/android-projects/.gradle-cache}"

GRADLE_ARGS=(-Dorg.gradle.daemon=true -Dorg.gradle.jvmargs="$GRADLE_JVMARGS")
if [ -n "$OFFLINE_FLAG" ]; then
    GRADLE_ARGS+=("$OFFLINE_FLAG")
fi

case "$BUILD" in
  debug)   APK="app/build/outputs/apk/debug/app-debug.apk"   ; TASK="assembleDebug" ;;
  release) APK="app/build/outputs/apk/release/app-release.apk"; TASK="assembleRelease" ;;
  --build-only)
    echo "==> Режим только сборки (без установки)"
    bash gradlew assembleDebug assembleRelease "${GRADLE_ARGS[@]}"
    echo "==> Готово (только сборка)"
    exit 0
    ;;
  *) echo "Неверная сборка: $BUILD (используйте debug|release|--build-only)" >&2; exit 1 ;;
esac

echo "==> Сборка $TASK"
bash gradlew "$TASK" "${GRADLE_ARGS[@]}"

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

# Для release загружаем APK на устройство один раз и переиспользуем его
# для pm install и обновления Magisk-модуля (экономит передачу по WireGuard).
if [ "$BUILD" = "release" ]; then
    MAGISK_APK_PATH="/data/adb/modules/teyes_launcher9/system/priv-app/Launcher9/Launcher9.apk"
    TMP_APK="/data/local/tmp/Launcher9.apk"
    echo "==> Загрузка и установка $APK ($BUILD) + обновление Magisk-модуля"
    adb -s "$SERIAL" push "$APK" "$TMP_APK"
    adb -s "$SERIAL" shell "pm install -r -t $TMP_APK && su -c 'cp $TMP_APK $MAGISK_APK_PATH && chmod 644 $MAGISK_APK_PATH' && rm -f $TMP_APK"
    echo "==> Magisk-модуль обновлён"
else
    echo "==> Установка $APK ($BUILD)"
    adb -s "$SERIAL" install -r "$APK"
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
