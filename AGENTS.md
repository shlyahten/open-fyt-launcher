# Правила и конфигурация среды разработки Android (Windows + CM4 ARM64 / Teyes UIS7862A)

## 1. Архитектура и расположение файлов
- **Хосты сборки (актуальны оба):**
  - **Windows-машина** (основной хост для финальных release-сборок, полного гейта проверок и эмулятора): Windows 11 Pro, AMD Ryzen 7 5700X 8C/16T, 32 ГБ RAM. `clean assembleDebug` ~20–25 с, инкрементальная ~1–10 с, `clean assembleDebug assembleRelease` ~50 с.
    - Рабочая копия: `D:\Development\Android\Launcher\android-projects\my-android-app`.
    - Android SDK: `C:\Users\Admin\AppData\Local\Android\Sdk` (`platforms/android-29`, `android-37.0`, `build-tools/36.0.0`, `platform-tools`, `emulator`).
    - JDK: `C:\Program Files\Android\Android Studio\jbr` (JBR 25.0.4, JDK 25 LTS); fallback — `D:\Development\Android\Launcher\tools\jdk-21` (Temurin 21.0.13.1). В `PATH` лежит JDK 26 — для Gradle всегда задавать `JAVA_HOME` явно.
    - Кэш Gradle: `D:\Development\Android\Launcher\android-projects\.gradle-cache` (`GRADLE_USER_HOME`).
  - **CM4 ARM64** (для быстрых `debug`-правок, диагностики и деплоя по WireGuard; также сервер WireGuard `192.168.2.114` и архив `/mnt/hdd/android-projects` / `\\192.168.2.114\HDD\android-projects`): Linux `aarch64`, 3.7 ГБ RAM + 4 ГБ swap.
    - Рабочая копия: `/home/pi/FYT-Launcher`.
    - Android SDK: `/home/pi/Android/Sdk` (`platforms/android-37.0`, `build-tools/36.0.0`, `platform-tools`); `local.properties` → `sdk.dir=/home/pi/Android/Sdk`.
    - Адаптация `build-tools` под ARM64: `/home/pi/Android/Sdk/build-tools/36.0.0/zipalign` — симлинк на `/usr/lib/android-sdk/build-tools/debian/zipalign`; `aidl` — обёртка над нативным Debian `aidl`, вырезающая `@JavaOnlyStableParcelable` из `android-37.0/framework.aidl`; `aapt2` задаётся через `android.aapt2FromMavenOverride` (`/home/pi/.gradle/gradle.properties` и `/mnt/hdd/android-projects/.gradle-cache/gradle.properties`).
    - Кэш Gradle: `/mnt/hdd/android-projects/.gradle-cache` (`GRADLE_USER_HOME`).
- **Целевое устройство (ГУ Teyes):** `ums512_1h10_Natv` (UIS7862A, `arm64-v8a`), Android 10 (SDK 29), экран `2000×1200 @ 46.0 Гц` (физическая панель `1200×2000` с `ROT_90`), 6 ГБ RAM, root (Magisk 30.7), ADB через WireGuard `10.8.0.3:5555`.

## 2. Критические правила запуска сборки (Gradle)
1. **Стратегия по умолчанию:**
   - **Итерации и проверка правок:** собирать **`debug`** (`assembleDebug` — на CM4 ~1.5–2.5 мин без R8).
   - **Финальная сборка на ГУ / в Magisk:** собирать **`release`** (`assembleRelease`, R8 minify + shrink — на CM4 ~9.5–11.5 мин из-за R8).
2. **CM4 ARM64 (`./deploy.sh` / `bash gradlew`):**
   - Для снижения нагрузки на память (3.7 ГБ RAM) переопределять `-Xmx4096m` из `gradle.properties` на `-Xmx2048m` и включать `org.gradle.daemon=true` (уже реализовано в `./deploy.sh`, также поддерживается `--offline`).
   - Пример: `./deploy.sh 10.8.0.3:5555 debug` или `./deploy.sh 10.8.0.3:5555 release --offline`.
3. **Windows (PowerShell):**
   - Сборка только с локального диска (`D:\Development\Android\Launcher\android-projects\my-android-app`), не с UNC-шары.
   ```powershell
   $env:GRADLE_USER_HOME = 'D:\Development\Android\Launcher\android-projects\.gradle-cache'
   $env:JAVA_HOME        = 'C:\Program Files\Android\Android Studio\jbr'
   .\gradlew.bat assembleDebug
   .\check.ps1          # быстрый инкрементальный прогон (assemble + lintRelease + testDebugUnitTest)
   .\check.ps1 -Clean   # полный релизный гейт с clean
   ```
   - На хосте `x86_64` `aapt2FromMavenOverride`, обёртка `aidl` и лимит `-Xmx2048m` не нужны — официальные бинарники из `build-tools` работают нативно.
4. **Версии и конфигурация:** Gradle `9.9.4`, AGP `9.5.3`, Kotlin — встроенный в AGP `2.2.10` (плагин `org.jetbrains.kotlin.android` не применяется), `buildToolsVersion` не задаётся (AGP берёт `36.0.0`), `compileSdk = 37`, `targetSdk = 34`, `minSdk = 24`, `compileOptions` — Java 17. Версии зависимостей — в `gradle/libs.versions.toml`.
5. **Оптимизации APK (`app/build.gradle.kts`):** `androidResources.localeFilters += listOf("en", "ru")`, подпись `enableV1Signing = false` + `enableV2Signing = true` (для `minSdk = 24` достаточно V2).
6. **`gradle.properties`:** `org.gradle.daemon=true`, `org.gradle.parallel=true`, `org.gradle.caching=true`, `org.gradle.configuration-cache=true`, `org.gradle.jvmargs=-Xmx4096m` (для Windows; на CM4 переопределяется на `-Xmx2048m`). `lintRelease` — 0 errors (system-permissions в `app/lint.xml`); 33 JVM unit-теста (`LauncherPureLogicTest` + `LauncherRefactorTests`).
7. **Ключ подписи:** Windows-путь `D:/Development/Android/Launcher/android-projects/tools/aosp-keys/platform.p12` с автоматическим Linux-fallback `/mnt/hdd/android-projects/tools/aosp-keys/platform.p12` в `app/build.gradle.kts`.
8. **Эмулятор (Windows):** `emulator -avd Teyes_UIS7862A_API29` (`emulator-5554`, API 29 `x86_64`, `2000×1200@160`). После установки обязателен `set-home-activity com.android.launcher9/.LauncherActivity` — в системе уже есть `com.android.launcher3`.

## 3. Ограничения SDK, зависимостей и памяти (Android 10 / API 29)
- **Целевая платформа:** `compileSdk = 37`, `targetSdk = 34`, `minSdk = 24`. На ГУ с API 29 рантайм ведёт себя как API 29 (`min(device_sdk, targetSdk)`).
- **UI-стек:** Классический Android Views (XML) + ViewBinding + Material 3 (Views), без Jetpack Compose, Dagger/Hilt.
- **Зависимости:** `appcompat:1.8.0`, `constraintlayout:2.2.2`, `recyclerview:1.4.0`, `core-ktx:1.19.1`, `kotlinx-coroutines-android:1.11.0`, `com.google.android.material:material:1.14.0` (`junit:4.13.2` для unit-тестов). `core-ktx 1.19.x` требует `compileSdk 37` и AGP ≥ 9.1.
- **Управление ОЗУ (справочно):** На ГУ 6 ГБ RAM, при этом свободной памяти обычно мало (~121 МБ free, активен zram/swap ~1.5 ГБ). Жёсткий потолок PSS не фиксируется (фактические замеры текущего release: ~`49.4 МБ` сразу после установки, ~`71 МБ` в активной работе с PiP). Обязательны отдельные `LruCache`:
  - `IconCache` — 8 МБ (`O(1)` lookup без Main-thread `PackageManager` IPC),
  - `ArtworkLoader` — 8 МБ (`ARGB_8888`, даунскейл `504×688`),
  - `RadioLogoRepository` — 2 МБ.
  `WallpaperStore` использует потоковый `ImageDecoder` (`ALLOCATOR_SOFTWARE` + `MEMORY_POLICY_LOW_RAM` на API 28+) и `trimMemory()`. Запрещены переиспользование/recycle чужих, кэшированных или привязанных к `View` битмапов и утечки `Context` (модальные PiP-хуки в `UiUtils` держат `WeakReference<Activity>`).

## 4. Контракты лаунчера, прошивки и рендеринга (Teyes / FYT / LSEC)
1. **Префикс пакета:** `applicationId` обязан начинаться с `com.android.launcher` (`com.android.launcher9`), иначе `services.jar` (`ActivityStarter.getLaunchStack`) отклонит запуск в стек `WINDOWING_MODE_MPIP` (`mode=6`, `force_pip=true`).
2. **Системная подпись и UID:** Сборка подписывается эталонным AOSP platform key (`platform.p12`, SHA-256 `C8:A2:E9:BC:…:2A:B8`) с `android:sharedUserId="android.uid.system"` (`uid=1000`) и белым списком `privapp-permissions-com.android.launcher9.xml`. Для переключения `HOME` в `SwitchLauncherActivity` используются права `MANAGE_ROLE_HOLDERS` и `SET_PREFERRED_APPLICATIONS` (оба уровня `signature`, `privapp-permissions` не требуют).
3. **Рендеринг `mdpi-compat` (`1dp = 1px`) и загрузка иконок:**
   - Прошивка отдаёт ресурсам приложения `density = 1.0` (`160 dpi`) при физическом экране `2000×1200`. Вёрстку и размеры в XML задавать в **`px`**, а не в `dp`/`sp`.
   - `IconCache` обязан загружать ресурсы иконок через `getResourcesForApplication().getDrawableForDensity(..., DisplayMetrics.DENSITY_XXXHIGH, null)` (иначе `PackageManager` отдаёт `mdpi` `48×48 px`), растеризовать адаптивные/векторные `Drawable` сразу в целевой `sizePx` и включать в ключ кэша `componentName:iconRes` (для корректного обновления `<activity-alias>`, например выбора логотипа в YouTube ReVanced).
4. **Ограничения композитора на ГУ (`46.0 Гц` / `Disable HWC - SF`):**
   - Экран работает на `46.0 fps` (VSYNC `21.74 мс`, физические `1200×2000` с `ROT_90`). При активном PiP (`numLayers=9`) вендорный `hwcomposer@2.1` переводит все слои в `CLIENT` (GPU) композитинг (`forceClientComposition=false`).
   - Любая непрерывная покадровая анимация в лаунчере заставляет `SurfaceFlinger` перекомпозитить весь экран `2000×1200` через Mali-G52 параллельно с навигатором. Следует избегать лишних `requestLayout()`, ненужных `clipToOutline` на родительских контейнерах с анимацией и постоянных фоновых перерисовок.
5. **Топ-бар, боковая панель и оверлей громкости:**
   - Правый верхний блок (`topBar`, `100px`) выровнен под `status_bar_tzy_h.xml` системного `SystemUI_2`; тап по пилюле — Mute (`cmd 0 [-3/-4/-5]`), по стрелке — broadcast `"com.syu.showvoldialog"` в `com.android.systemui`.
   - Индикаторы `topBar`: напряжение АКБ (`voltageCluster`), занятая RAM в `%` (`ramSwapCluster`, `/proc/meminfo`), температура CPU (`cpuTempCluster`, `/sys/class/thermal`: `cputop-thmzone` → `soc-thmzone` → `cluster0-thmzone`, подсветка при `≥75°C` / `≥85°C`), GPS (`gpsCluster`, `GnssStatus` `активно/видно`), Wi-Fi (яркая — подключён, приглушённая — включён), VPN (`TRANSPORT_VPN`, иконка ключа), Bluetooth и заряд BT-устройства. Все индикаторы отключаются в `SettingsActivity` (при отключении температуры CPU / RAM или GPS соответствующие опрос/подписка не запускаются).
   - Боковая панель: `tvSignal` отцентрирован по `hotseatBg` (`34px` текст, `40×40px` иконка уровня сигнала `0..4` + тип сети `5G`/`4G`/`H+`/`H`/`3G`/`E`/`2G`). Дублирующего индикатора мобильной сети в `topBar` нет.
   - Разрешения в манифесте: `ACCESS_WIFI_STATE`, `READ_PHONE_STATE`, `ACCESS_FINE_LOCATION` + `ACCESS_COARSE_LOCATION`; все слушатели привязаны к `onStart()`/`onStop()`.
6. **Напряжение АКБ (`FytMain.CB_VOLTAGE = 114`):**
   - Подтверждено на живом ГУ: приходит из `com.syu.ms.main` по коллбеку **`code = 114`** как сырое целое в десятых долях вольта (`116` = `11.6V`).
   - В `SettingsActivity` задаётся поправка калибровки `±0.1V` (диапазон `-3.0V .. +3.0V`, по умолчанию **`+0.4V`** — как в штатном `SystemUI_2`), применяемая и к тексту, и к порогам подсветки (`<11.8V` янтарный, `<11.2V` / `>15.2V` красный).
7. **Виджет музыки и `ensureMediaSource()`:**
   - В `ensureMediaSource()` при уходе с `RADIO` сбрасывать `APP_ID` в **`FytMain.AppId.NONE (0)`**, а **не** в `MEDIA_USB1 (8)` (иначе `com.syu.ms` автоматически запускает штатный `com.syu.music` при холодном запуске стороннего плеера вроде Spotify).
   - `musicProgress` поддерживает перемотку касанием/сдвигом (`MediaController.transportControls.seekTo`, вертикальный отступ касания `12px`); таймеры `tvPlayCur`/`tvPlayTotal` имеют фиксированную ширину `50px` (`tnum`, обновление при смене секунды); `marquee` включается только при переполнении ширины; скругление применяется к `ivAlbum` + `bg_music_scrim.xml` (без `cardMusic.clipToOutline`); тени `tvTrack`/`tvArtist` сохранены.
8. **Implicit broadcasts и whitelist сервисов (Android 10):** Прошивочные broadcasts (`com.lsec.pipdie`, `com.lsec.tyz.action.voice.launcher.nextpip`, `...fullscreen`, `com.syu.onlineradio.data/.message`) регистрировать динамически в `App.onCreate()` (один раз на процесс). Там же работает process-level keep-alive `sqlfmserver` (`App.observeRadioKeepAlive()`) при `APP_ID == RADIO`, благодаря чему UI-коллекторы `LauncherActivity` безопасно останавливаются в `onStop()`. Для обхода `ActiveServices.lsecStartAllow()` обязательно `setprop persist.lsec.launcher com.android.launcher9`.
9. **AIDL `update` и NLS:** `IModuleCallback.aidl` должен использовать метод **`update`** (boot classpath `framework.jar` требует именно его, не `onUpdate`), с R8 keep-правилами; в `enabled_notification_listeners` писать `pkg/cls` **без `:0`**. Громкость MCU — шкала 0..36; автозапуск PiP — с задержкой 400 мс без чтения `isStackVisible()` на холодном старте.

## 5. Деплой, WireGuard и безопасный откат на ГУ
1. **WireGuard на CM4:** интерфейс `wg-teyes` (`/etc/wireguard/wg-teyes.conf`, без секретов в репозитории): `Address = 10.8.0.4/32`, `AllowedIPs = 10.8.0.0/24` (без перенаправления DNS), `Endpoint = 192.168.2.114:51820`.
2. **Установка и обновление:**
   - **CM4:** `./deploy.sh 10.8.0.3:5555 debug` (быстрые итерации) или `./deploy.sh 10.8.0.3:5555 release [--offline]` (единый `adb push` для `pm install -r -t` и обновления `/data/adb/modules/teyes_launcher9/system/priv-app/Launcher9/Launcher9.apk`).
   - **Windows:** `.\deploy.ps1 -Build release -Serial 10.8.0.3:5555` (fallback `adb push` + `pm install -r -t`, синхронизация Magisk-модуля и `module.prop`, `persist.lsec.launcher`, HOME и `input keyevent 3`).
   - При первичной установке или сбросе разрешений убедиться, что выданы `ACCESS_FINE_LOCATION` и `READ_PHONE_STATE` (`pm grant com.android.launcher9 ...`).
3. **HOME без `am start`:** После обновления обязательно `cmd package set-home-activity com.android.launcher9/.LauncherActivity` и запуск через `input keyevent 3` — **не** `am start` (иначе создаётся второй `LauncherActivity` и растёт PSS).
4. **Сбор диагностики и откат:** Снимать состояние ГУ через `.\hu-capture.ps1` (Windows) или `adb` (`uiautomator dump` на ГУ часто падает с idle timeout). Категорически запрещено удалять/отключать `com.android.launcher8`; откат:
   `adb -s 10.8.0.3:5555 shell cmd package set-home-activity com.android.launcher8/.Launcher` и `setprop persist.lsec.launcher com.android.launcher8`.

## 6. Штатные APK прошивки и архив (не путать с нашим лаунчером)
- Оригинальные APK и декомпиляты лежат в архиве `/mnt/hdd/android-projects/launcher-re/` (`apk/`: `launcher8.apk` 61 МБ targetSdk 26, `launcher4.apk`, `launcher6.apk`, `Launcher3.apk`, `framework-res.apk`; `apk/syu/` — FYT-приложения и `launcher8_libs/`; `apk/framework/` — `framework.jar`/`services.jar`; `decompiled_com.syu.ms/` и др.; дампы в `dumps/`).
- Все штатные APK подписаны тем же AOSP platform key (`c8a2e9bc…92ab8`), что и `tools/aosp-keys/platform.p12`, поэтому ставятся на эмулятор как `uid=1000`.
- `launcher8/4/6` и `SystemUI_2.apk` (`/fem/priv-app/SystemUI_2/SystemUI_2.apk`, содержит `com.syu.view.VoltageView` и читает `persist.fyt.voltage_visible` / `com.syu.voltage.visible`) защищены **KiwiVM**: код и `lib/` отсутствуют в APK, байткод на диске зашифрован, нативные библиотеки — `armeabi-v7a` из `/oem/app/.../lib/arm/`. **На x86_64-эмуляторе не запускаются** (`UnsatisfiedLinkError: libkadp.so` в `StubApplication.<clinit>`), запускать только на реальном ГУ.
- В `logcat` ГУ периодически встречается сторонний `FATAL EXCEPTION` от `ru.teyes.update` (`SocketService.getConnectedWifiMacAddress`, `NullPointerException`) — к `com.android.launcher9` он не относится.
- После экспериментов на эмуляторе удалять нерабочий пакет (`adb uninstall com.android.launcher8`) и возвращать HOME на `com.android.launcher9/.LauncherActivity`.
