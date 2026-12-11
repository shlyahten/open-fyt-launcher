# my-android-app — аналог лаунчера Teyes (Этап 4, MVP)

Пакет: **`com.android.launcher9`** (префикс `com.android.launcher*` обязателен для маршрутизации
`WINDOWING_MODE_MPIP` в `services.jar`, см. `../launcher-re/ANALYSIS.md` §3.2).

## Стек и ограничения
- Kotlin + классический XML + ViewBinding, без Compose/Dagger/Hilt.
- `compileSdk = 29`, `targetSdk = 29`, `minSdk = 24` (Android 10 Teyes UIS7862A).
- Зависимости: `appcompat:1.3.1`, `constraintlayout:2.0.4`, `kotlinx-coroutines-android:1.6.1`.
- AGP **8.5.2**, Gradle **8.7**, JDK 21.
- Иконки приложений: `IconCache` — LruCache **8 МБ** + даунскейл битмапов.

## Подпись (эталонный AOSP platform key)
`app/build.gradle.kts` → `signingConfigs.create("platform")`:
- keystore: `/mnt/hdd/android-projects/tools/aosp-keys/platform.p12` (PKCS12, alias `platform`, пароль `android`);
- создан из публичных `platform.pk8` + `platform.x509.pem`;
- отпечаток SHA-256: `C8:A2:E9:BC:CF:59:7C:2F:B6:DC:66:BE:E2:93:FC:13:F2:FC:47:EC:77:BC:6B:2B:0D:52:C1:1F:51:19:2A:B8`
  (совпадает с подписью `com.android.launcher8` на ГУ).
- `debug`/`release` подписываются этим ключом; `AndroidManifest.xml` содержит
  `android:sharedUserId="android.uid.system"`.

## Сборка
```bash
cd /mnt/hdd/android-projects/my-android-app
GRADLE_USER_HOME=/mnt/hdd/android-projects/.gradle-cache bash gradlew assembleDebug --no-daemon
```
Результат: `app/build/outputs/apk/debug/app-debug.apk` (~3.2 МБ).

Проверка подписи:
```bash
/home/pi/android-sdk/build-tools/29.0.3/apksigner verify --verbose --print-certs \
  app/build/outputs/apk/debug/app-debug.apk
```

### Особенности хоста ARM64
- `android.aapt2FromMavenOverride=/home/pi/android-sdk/build-tools/29.0.3/aapt2` (в `gradle.properties`).
- AGP 8.5 требует build-tools 34.0.0, но они x86_64. `aidl` из `build-tools/34.0.0` заменён
  wrapper-скриптом на ARM64 `build-tools/29.0.3/aidl` (x86_64-бинарь сохранён как `aidl.x86_64`).
- `kotlin.compiler.execution.strategy=in-process` — экономия ОЗУ CM4.

## Реализованный MVP
| Компонент | Назначение |
|---|---|
| `ui/activity_launcher.xml` | главный экран 2000×1200: левая панель, медиа-карточка, плейсхолдер PiP `[822,130][1966,766]`, док, радио |
| `MpipController` | `persist.launcher.packagename`, `sys.lsec.pip_rect`, запуск с `force_pip=true`, fullscreen без флага, `ActivityManager.setPinnedStackVisible()` через reflection |
| `PipCommandReceiver` | реакции на `com.lsec.pipdie`, `...nextpip`, `...fullscreen` |
| `MusicReceiverService` | `Intent("com.fyt.launcher.music")` + extras `title/play_artist/play_state/play_cur/play_total/play_path` |
| `RadioController` | AIDL `com.syu.ipc.IRemoteModule`/`IModuleCallback`, bind `com.syu.ms.radio`, cmd 0/1/25, колбэк частоты |
| `IconCache` | LruCache 8 МБ, даунскейл иконок дока |
| `BootReceiver` | восстановление свойств PiP после загрузки |

## Ограничения MVP / следующие шаги
- App Drawer — простой список приложений (AlertDialog), без собственной сетки.
- Колбэки радио: отображается частота (код 0) и диапазон (код 1); полный набор кодов — в `ANALYSIS.md` §4.7.2.
- Выход в fullscreen из PiP: по клику на область PiP при видимом стеке.
- Деплой (Этап 5): Magisk-модуль `/system/priv-app/com.android.launcher9/` + выбор HOME.

## Деплой на ГУ (Этап 5, выполнено 10.12.2026)
- Модуль: `/mnt/hdd/android-projects/magisk-launcher9.zip` (md5 `bc2eb7b87e954bec7ea09530f6a3fe99`),
  внутри: `system/priv-app/Launcher9/Launcher9.apk` + `system/etc/permissions/privapp-permissions-com.android.launcher9.xml`.
- Установка: `magisk --install-module` + reboot. Пакет: `uid=1000`, `sharedUser=android.uid.system`, `codePath=/system/priv-app/Launcher9` (+ data update).
- Все signature|privileged права выданы: `MANAGE_ACTIVITY_STACKS`, `REAL_GET_TASKS`, `INTERACT_ACROSS_USERS(_FULL)`, `WRITE_SECURE_SETTINGS`, `STATUS_BAR`, `BIND_APPWIDGET`, `CAPTURE_VIDEO_OUTPUT`, `REAL_GET_TASKS` и др.
- HOME: `cmd package set-home-activity com.android.launcher9/.LauncherActivity`.
- Проверено: MPIP-стек `mode=6` bounds `822,130–1966,766`; PiP show/hide через `setPinnedStackVisible`; `nextpip` переключает на `com.teyes.TeyesVision`; откат на launcher8 работает.
- PSS: **35 062 KB (~34.2 МБ)** против 122.3 МБ оригинала; крашей нет.
- Откат: `adb shell cmd package set-home-activity com.android.launcher8/.Launcher`.

> Примечание: после `adb install -r` (обновление поверх system-приложения) home-activity может сброситься — повторно выполнить `set-home-activity`.
