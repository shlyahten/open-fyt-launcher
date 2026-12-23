# Правила и конфигурация среды разработки Android (Windows-хост / Teyes UIS7862A)

## 1. Архитектура и расположение файлов
- **Хост сборки:** локальная Windows-машина (Windows 11 Pro, AMD Ryzen 7 5700X 8C/16T, 32 ГБ RAM). `clean assembleDebug` ~20–25 с, инкрементальная ~1–10 с (daemon + configuration/build cache), `clean assembleDebug assembleRelease` ~50 с; дополнительно доступны локальные виртуальные устройства.
- **Рабочая копия (источник истины):** `D:\Development\Android\Launcher\android-projects\my-android-app`.
- **Android SDK:** `C:\Users\Admin\AppData\Local\Android\Sdk` (`platforms/android-29`, `android-37.0`, `build-tools/36.0.0`, `platform-tools`, `emulator`); в `local.properties` → `sdk.dir=C\:\\Users\\Admin\\AppData\\Local\\Android\\Sdk`.
- **JDK:** `C:\Program Files\Android\Android Studio\jbr` (JBR 25.0.4, JDK 25 LTS). Fallback для отката — `D:\Development\Android\Launcher\tools\jdk-21` (Temurin 21.0.13.1). В `PATH` лежит JDK 26 — для Gradle всегда задавать `JAVA_HOME` явно.
- **Кэш Gradle:** `D:\Development\Android\Launcher\android-projects\.gradle-cache` (через `GRADLE_USER_HOME`); дистрибутив `gradle-9.9.4-bin` распакован.
- **CM4 `192.168.2.114` и шара `\\192.168.2.114\HDD\android-projects`:** архив/бэкап и сервер WireGuard. ARM-сборка (`/home/pi/android-sdk`, `aapt2FromMavenOverride`, wrapper `aidl`, `bash gradlew`) — устаревший путь, не использовать; из UNC-каталога `gradlew.bat` вообще не запускается.
- **Целевое устройство (ГУ Teyes):** `ums512_1h10_Natv` (UIS7862A, `arm64-v8a`), Android 10 (SDK 29), экран `2000×1200`, root (Magisk 30.7), ADB через WireGuard `10.8.0.3:5555`.

## 2. Критические правила запуска сборки (Gradle, Windows)
1. **Каталог:** сборка только из `D:\Development\Android\Launcher\android-projects\my-android-app` (локальный диск, не UNC-шара).
2. **Окружение и запуск (PowerShell):**
   ```powershell
   $env:GRADLE_USER_HOME = 'D:\Development\Android\Launcher\android-projects\.gradle-cache'
   $env:JAVA_HOME        = 'C:\Program Files\Android\Android Studio\jbr'
   .\gradlew.bat assembleDebug
   .\check.ps1    # полный гейт: clean + debug/release + lintRelease + unit + apksigner
   ```
3. **Хост x86_64:** `android.aapt2FromMavenOverride`, wrapper-скрипт `aidl`, `bash gradlew` и лимит `-Xmx2048m` больше не нужны — официальные `aapt2`/`aidl` из `build-tools` работают нативно.
4. **Версии:** Gradle `9.9.4`, AGP `9.5.3`, Kotlin — встроенный в AGP `2.2.10` (плагин `org.jetbrains.kotlin.android` не применяется), `buildToolsVersion` не задаётся (AGP берёт `36.0.0`), `compileSdk = 37`, `targetSdk = 34`, `minSdk = 24`, `compileOptions` — Java 17. Версии зависимостей — в `gradle/libs.versions.toml`.
5. **`gradle.properties`:** `org.gradle.daemon=true`, `org.gradle.parallel=true`, `org.gradle.caching=true`, `org.gradle.configuration-cache=true`, `org.gradle.jvmargs=-Xmx4096m`. `lintRelease` — 0 errors (system-permissions в `app/lint.xml`); 33 JVM unit-теста (`LauncherPureLogicTest` + `LauncherRefactorTests`).
6. **Ключ подписи:** абсолютный Windows-путь `D:/Development/Android/Launcher/android-projects/tools/aosp-keys/platform.p12` (с Linux-fallback `/mnt/hdd/android-projects/tools/aosp-keys/platform.p12` в `app/build.gradle.kts`); при переносе проекта путь правится вместе с `local.properties`.
7. **Эмулятор:** `emulator -avd Teyes_UIS7862A_API29` (`emulator-5554`, API 29 `x86_64`, `2000×1200@160`). После установки обязателен `set-home-activity com.android.launcher9/.LauncherActivity` — в системе уже есть `com.android.launcher3`.

## 3. Ограничения SDK и зависимостей (Teyes ГУ — Android 10 / API 29)
- **Целевая платформа:** `compileSdk = 37`, `targetSdk = 34`, `minSdk = 24`. На устройстве с API 29 рантайм ведёт себя как API 29 (`min(device_sdk, targetSdk)`).
- **UI-стек:** Классический Android Views (XML) + ViewBinding + Material 3 (Views), без Jetpack Compose, Dagger/Hilt.
- **Совместимость библиотек:** текущие версии — `appcompat:1.8.0`, `constraintlayout:2.2.2`, `recyclerview:1.4.0`, `core-ktx:1.19.1`, `kotlinx-coroutines-android:1.11.0`, `com.google.android.material:material:1.14.0` (`junit:4.13.2` для unit-тестов). `core-ktx 1.19.x` требует `compileSdk 37` и AGP ≥ 9.1; на эмуляторе API 29 PSS release ~42–50 МБ (было ~44 МБ до обновления библиотек).
- **Лимит ОЗУ на ГУ:** На устройстве острый дефицит свободной RAM (<100 МБ free, активен zram). Целевой PSS лаунчера — **до 40–65 МБ** (реальный замер v5 release на ГУ после `force-stop` + HOME: **38.4 МБ**, сразу после установки **42.9 МБ**). Обязательны отдельные `LruCache` для `IconCache` (8 МБ, `O(1)` lookup без Main-thread `PackageManager` IPC), `ArtworkLoader` (8 МБ, `ARGB_8888`, даунскейл `504×688`) и `RadioLogoRepository` (2 МБ); `WallpaperStore` использует потоковый `ImageDecoder` (`ALLOCATOR_SOFTWARE` + `MEMORY_POLICY_LOW_RAM` на API 28+) и `trimMemory()`. Запрещены переиспользование/recycle чужих, кэшированных или привязанных к `View` битмапов и утечки `Context` (модальные PiP-хуки в `UiUtils` держат `WeakReference<Activity>`).

## 4. Контракты лаунчера и прошивки (Teyes / FYT / LSEC)
1. **Префикс пакета:** `applicationId` обязан начинаться с `com.android.launcher` (`com.android.launcher9`), иначе `services.jar` (`ActivityStarter.getLaunchStack`) отклонит запуск в стек `WINDOWING_MODE_MPIP` (`mode=6`, `force_pip=true`).
2. **Системная подпись и UID:** Сборка подписывается эталонным AOSP platform key (`D:\Development\Android\Launcher\android-projects\tools\aosp-keys\platform.p12`, SHA-256 `C8:A2:E9:BC:…:2A:B8`) с `android:sharedUserId="android.uid.system"` (`uid=1000`) и белым списком `privapp-permissions-com.android.launcher9.xml`. Для переключения `HOME` в `SwitchLauncherActivity` используются права `MANAGE_ROLE_HOLDERS` и `SET_PREFERRED_APPLICATIONS` (оба уровня `signature`, `privapp-permissions` не требуют).
   - **Топ-бар и оверлей громкости:** правый верхний блок (`topBar`, `100px`) выровнен 1-в-1 под `status_bar_tzy_h.xml` системного `SystemUI_2`; тап по пилюле вызывает Mute (`cmd 0 [-3/-4/-5]`), а тап по стрелке — broadcast `"com.syu.showvoldialog"` в `com.android.systemui`. В `topBar` также выводятся индикаторы Wi-Fi, VPN и GPS (`GnssStatus`, в манифесте задана пара `ACCESS_FINE_LOCATION` + `ACCESS_COARSE_LOCATION`), а в боковой панели — индикатор сотовой сети; все слушатели привязаны к `onStart()`/`onStop()`.
3. **Рендеринг `mdpi-compat` (`1dp = 1px`):** Прошивка отдаёт ресурсам приложения `density = 1.0` (`160 dpi`) при физическом экране `2000×1200`. Вёрстку и размеры в XML задавать в **`px`** (по геометрии из `launcher-re/ANALYSIS.md` §2.2), а не в `dp`/`sp`.
4. **Implicit broadcasts и whitelist сервисов (Android 10):** Прошивочные broadcasts (`com.lsec.pipdie`, `com.lsec.tyz.action.voice.launcher.nextpip`, `...fullscreen`, `com.syu.onlineradio.data/.message`) регистрировать динамически в `App.onCreate()` (один раз на процесс). Там же работает process-level keep-alive `sqlfmserver` (`App.observeRadioKeepAlive()`) при `APP_ID == RADIO`, благодаря чему UI-коллекторы `LauncherActivity` безопасно останавливаются в `onStop()`. Для обхода `ActiveServices.lsecStartAllow()` обязательно `setprop persist.lsec.launcher com.android.launcher9`.
5. **AIDL `update` и NLS:** `IModuleCallback.aidl` должен использовать метод **`update`** (boot classpath `framework.jar` требует именно его, не `onUpdate`), с R8 keep-правилами; в `enabled_notification_listeners` писать `pkg/cls` **без `:0`**. Громкость MCU — шкала 0..36; автозапуск PiP — с задержкой 400 мс без чтения `isStackVisible()` на холодном старте.

## 5. Деплой и безопасный откат на ГУ
1. **Установка и обновление:** Использовать `.\deploy.ps1 -Build release -Serial 10.8.0.3:5555` (умеет fallback `adb push` + `pm install -r -t`, синхронизацию `/data/adb/modules/teyes_launcher9/` APK и `module.prop`, установку `persist.lsec.launcher`, HOME и `input keyevent 3`).
2. **HOME без `am start`:** После обновления системы/лаунчера обязательно `cmd package set-home-activity com.android.launcher9/.LauncherActivity` и запуск через `input keyevent 3` — **не** `am start` (иначе создаётся второй `LauncherActivity` и PSS растёт вдвое).
3. **Сбор диагностики и откат:** Снимать состояние ГУ через `.\hu-capture.ps1` (`uiautomator dump` на ГУ часто падает с idle timeout). Категорически запрещено удалять/отключать `com.android.launcher8`; откат:
   `adb -s 10.8.0.3:5555 shell cmd package set-home-activity com.android.launcher8/.Launcher` и `setprop persist.lsec.launcher com.android.launcher8`.

## 6. Штатные APK прошивки (не путать с нашим лаунчером)
- Все оригинальные APK сняты с ГУ и лежат в `launcher-re/apk/`: `launcher8.apk` (штатный HOME, 61 МБ, targetSdk 26), `launcher4.apk`, `launcher6.apk`, `Launcher3.apk` (AOSP Quickstep), `framework-res.apk`; в `apk/syu/` — FYT-приложения и `launcher8_libs/`; в `apk/framework/` — `framework.jar`/`services.jar` ГУ.
- Все они подписаны тем же AOSP platform key (`c8a2e9bc…92ab8`), что и `tools/aosp-keys/platform.p12`, поэтому ставятся на эмулятор как `uid=1000`.
- `launcher8/4/6` защищены KiwiVM: код и `lib/` отсутствуют в APK, нативные библиотеки — `armeabi-v7a` из `/oem/app/.../lib/arm/`. **На x86_64-эмуляторе не запускаются** (`UnsatisfiedLinkError: libkadp.so` в `StubApplication.<clinit>`), плюс нужны классы `com.syu.*` из `framework.jar` ГУ. Запускать только на реальном ГУ. Подробности и команды — `..\AGENTS.md` §9.
- После экспериментов удалять нерабочий пакет (`adb uninstall com.android.launcher8`) и возвращать HOME на `com.android.launcher9/.LauncherActivity`.
