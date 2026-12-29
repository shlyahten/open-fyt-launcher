#!/usr/bin/env bash
set -euo pipefail

# Builds all 4 release artifacts for open-fyt-launcher:
#   1. Launcher9-<tag>-release.apk
#   2. open-fyt-launcher-universal-install-<tag>.zip
#   3. open-fyt-launcher-universal-uninstall-<tag>.zip
#   4. open-fyt-launcher-magisk-<tag>.zip
#
# Usage: scripts/build-release-artifacts.sh <tag> <version_code> [apk_path] [out_dir]

TAG="${1:?Usage: build-release-artifacts.sh <tag> <version_code> [apk_path] [out_dir]}"
VERSION_CODE="${2:?Usage: build-release-artifacts.sh <tag> <version_code> [apk_path] [out_dir]}"
APK_SRC="${3:-app/build/outputs/apk/release/app-release.apk}"
OUT_DIR="${4:-build/release-artifacts}"

ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
RECOVERY_DIR="$ROOT_DIR/dist/recovery-installer"
MAGISK_DIR="$ROOT_DIR/dist/magisk-module"
PERM_SRC="$RECOVERY_DIR/lsec_updatesh/permissions/privapp-permissions-com.android.launcher9.xml"

if [ ! -f "$APK_SRC" ]; then
  echo "ERROR: APK not found: $APK_SRC" >&2
  exit 1
fi

rm -rf "$OUT_DIR"
mkdir -p "$OUT_DIR"
OUT_DIR="$(cd "$OUT_DIR" && pwd)"
APK_SRC="$(cd "$(dirname "$APK_SRC")" && pwd)/$(basename "$APK_SRC")"
STAGE="$(mktemp -d)"
trap 'rm -rf "$STAGE"' EXIT

strip_cr() {
  local file="$1"
  tr -d '\r' < "$file" > "$file.tmp" && mv "$file.tmp" "$file"
}

# 1. Standalone signed release APK
RELEASE_APK="$OUT_DIR/Launcher9-${TAG}-release.apk"
cp -f "$APK_SRC" "$RELEASE_APK"

# 2. Universal recovery INSTALL zip (with FYT lsec*update bootloaders)
INST="$STAGE/install"
mkdir -p "$INST/lsec_updatesh/Launcher9" "$INST/lsec_updatesh/permissions"
cp -f "$RECOVERY_DIR"/bootloaders/lsec*update "$INST/"
cp -f "$RECOVERY_DIR/lsec_updatesh/"*.sh "$INST/lsec_updatesh/"
cp -f "$APK_SRC" "$INST/lsec_updatesh/Launcher9/Launcher9.apk"
cp -f "$PERM_SRC" "$INST/lsec_updatesh/permissions/privapp-permissions-com.android.launcher9.xml"
cp -f "$RECOVERY_DIR/README_INSTALL.md" "$INST/README_INSTALL.md"
for f in "$INST/lsec_updatesh/"*.sh; do strip_cr "$f"; done
(cd "$INST" && zip -r -9 "$OUT_DIR/open-fyt-launcher-universal-install-${TAG}.zip" .)

# 3. Universal recovery UNINSTALL zip (ready to flash directly with bootloaders)
UNINST="$STAGE/uninstall"
mkdir -p "$UNINST/lsec_updatesh"
cp -f "$RECOVERY_DIR"/bootloaders/lsec*update "$UNINST/"
cp -f "$RECOVERY_DIR/uninstall_lsec_updatesh/"*.sh "$UNINST/lsec_updatesh/"
cat > "$UNINST/README_UNINSTALL.md" <<'EOF'
# Универсальное удаление Launcher9 (open-fyt-launcher)

Готовый архив для удаления **Launcher9** (`com.android.launcher9`) через штатный загрузчик FYT **без root и Magisk**.
Штатный лаунчер `com.android.launcher8` **не затрагивается**.

## Как удалить
1. Распакуйте содержимое этого архива в корень USB-флешки (FAT32).
2. Отключите все остальные USB-устройства от магнитолы.
3. Вставьте флешку в ГУ и дождитесь появления зелёной надписи **«Update success! Pls remove device»**.
4. Подождите 5 секунд и вытащите флешку. Лог сохраняется в `lsec_updatesh/uninstall_launcher9.log`.
EOF
for f in "$UNINST/lsec_updatesh/"*.sh; do strip_cr "$f"; done
(cd "$UNINST" && zip -r -9 "$OUT_DIR/open-fyt-launcher-universal-uninstall-${TAG}.zip" .)

# 4. Magisk module zip (id=teyes_launcher9)
MAG="$STAGE/magisk"
mkdir -p "$MAG/system/priv-app/Launcher9" "$MAG/system/etc/permissions"
cp -a "$MAGISK_DIR/." "$MAG/"
cp -f "$APK_SRC" "$MAG/system/priv-app/Launcher9/Launcher9.apk"
cp -f "$PERM_SRC" "$MAG/system/etc/permissions/privapp-permissions-com.android.launcher9.xml"
cat > "$MAG/module.prop" <<EOF
id=teyes_launcher9
name=Launcher9 (open-fyt-launcher)
version=${TAG}
versionCode=${VERSION_CODE}
author=shlyahten
description=Material 3 launcher for Teyes/FYT head units (UIS7862 / API 29) with PiP support.
EOF
strip_cr "$MAG/module.prop"
strip_cr "$MAG/customize.sh"
strip_cr "$MAG/service.sh"
strip_cr "$MAG/META-INF/com/google/android/update-binary"
strip_cr "$MAG/META-INF/com/google/android/updater-script"
(cd "$MAG" && zip -r -9 "$OUT_DIR/open-fyt-launcher-magisk-${TAG}.zip" .)

echo "Built artifacts in $OUT_DIR:"
ls -lh "$OUT_DIR"
