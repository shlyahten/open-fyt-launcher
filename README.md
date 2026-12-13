# my-android-app — аналог лаунчера Teyes (Этап 4, MVP)

Пакет: **`com.android.launcher9`** (префикс `com.android.launcher*` обязателен для маршрутизации
`WINDOWING_MODE_MPIP` в `services.jar`, см. `../launcher-re/ANALYSIS.md` §3.2).

## Стек и ограничения
- Kotlin + классический XML + ViewBinding, без Compose/Dagger/Hilt.
- `compileSdk = 37`, `targetSdk = 34`, `minSdk = 24` (Android 10 Teyes UIS7862A).
- Зависимости: `appcompat:1.8.0`, `constraintlayout:2.2.2`, `core-ktx:1.19.1`, `recyclerview:1.4.0`,
  `viewpager2:1.1.0`, `kotlinx-coroutines-android:1.11.0`, `material:1.14.0`.
- AGP **9.5.3**, Gradle **9.9.4**, встроенный Kotlin **2.2.10**, JDK 25 (Android Studio JBR), Java/Kotlin target 17.
- Иконки приложений: `IconCache` — LruCache **8 МБ** + даунскейл битмапов.

## Подпись (эталонный AOSP platform key)
`app/build.gradle.kts` → `signingConfigs.create("platform")`:
- keystore: `D:/Development/Android/Launcher/android-projects/tools/aosp-keys/platform.p12` (PKCS12, alias `platform`, пароль `android`);
- создан из публичных `platform.pk8` + `platform.x509.pem`;
- отпечаток SHA-256: `C8:A2:E9:BC:CF:59:7C:2F:B6:DC:66:BE:E2:93:FC:13:F2:FC:47:EC:77:BC:6B:2B:0D:52:C1:1F:51:19:2A:B8`
  (совпадает с подписью `com.android.launcher8` на ГУ).
- `debug`/`release` подписываются этим ключом; `AndroidManifest.xml` содержит
  `android:sharedUserId="android.uid.system"`.

## Сборка (Windows, PowerShell)
```powershell
$env:GRADLE_USER_HOME = 'D:\Development\Android\Launcher\android-projects\.gradle-cache'
$env:JAVA_HOME        = 'C:\Program Files\Android\Android Studio\jbr'
Set-Location 'D:\Development\Android\Launcher\android-projects\my-android-app'
.\gradlew.bat assembleDebug
.\check.ps1    # clean + debug/release + lintRelease + unit + apksigner
```
Результат: `app/build/outputs/apk/debug/app-debug.apk` (~7.4 МБ), release (R8) — ~3.0 МБ.
Версии зависимостей — `gradle/libs.versions.toml`; включены configuration cache, build cache, daemon и parallel.

Проверка подписи:
```powershell
$bt='C:\Users\Admin\AppData\Local\Android\Sdk\build-tools\36.0.0'
& 'C:\Program Files\Android\Android Studio\jbr\bin\java.exe' -jar "$bt\lib\apksigner.jar" `
  verify --verbose --print-certs app\build\outputs\apk\debug\app-debug.apk
```

### ARM64/CM4
ARM-сборка (`/home/pi/android-sdk`, `aapt2FromMavenOverride`, wrapper `aidl`, `bash gradlew`) удалена:
собираем только локально на Windows x86_64. `gradlew.bat` из UNC-каталога не запускается.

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
- Модуль: `D:\Development\Android\Launcher\android-projects\magisk-launcher9.zip` (md5 `bc2eb7b87e954bec7ea09530f6a3fe99`),
  внутри: `system/priv-app/Launcher9/Launcher9.apk` + `system/etc/permissions/privapp-permissions-com.android.launcher9.xml`.
- Установка: `magisk --install-module` + reboot. Пакет: `uid=1000`, `sharedUser=android.uid.system`, `codePath=/system/priv-app/Launcher9` (+ data update).
- Все signature|privileged права выданы: `MANAGE_ACTIVITY_STACKS`, `REAL_GET_TASKS`, `INTERACT_ACROSS_USERS(_FULL)`, `WRITE_SECURE_SETTINGS`, `STATUS_BAR`, `BIND_APPWIDGET`, `CAPTURE_VIDEO_OUTPUT`, `REAL_GET_TASKS` и др.
- HOME: `cmd package set-home-activity com.android.launcher9/.LauncherActivity`.
- Проверено: MPIP-стек `mode=6` bounds `822,130–1966,766`; PiP show/hide через `setPinnedStackVisible`; `nextpip` переключает на `com.teyes.TeyesVision`; откат на launcher8 работает.
- PSS: **35 062 KB (~34.2 МБ)** против 122.3 МБ оригинала; крашей нет.
- Откат: `adb shell cmd package set-home-activity com.android.launcher8/.Launcher`.

> Примечание: после `adb install -r` (обновление поверх system-приложения) home-activity может сброситься — повторно выполнить `set-home-activity`.
