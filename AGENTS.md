# Правила и конфигурация среды разработки Android (Raspberry Pi CM4 / Teyes UIS7862A)

## 1. Архитектура и расположение файлов
- **Хост сборки:** Raspberry Pi CM4 (`aarch64` / ARM64), Debian 13, OpenJDK 21.
- **Локальный SDK:** `/home/pi/android-sdk` (остается на локальном диске CM4).
- **Рабочая директория и кэш:** Все исходники, папки `build` и кэш Gradle находятся на Samba-шаре `/mnt/hdd/android-projects/`.
- **Ограничение локального диска:** На системном разделе `/` мало свободного места (~3.6 ГБ). Категорически запрещено хранить проекты или кэш Gradle в `/home/pi/`.
- **Целевое устройство (ГУ Teyes):** `ums512_1h10_Natv` (UIS7862A, `arm64-v8a`), Android 10 (SDK 29), экран `2000×1200`, root (Magisk 30.7), ADB через WireGuard `10.8.0.3:5555`.

## 2. Критические правила запуска сборки (Gradle)
1. **Переменная кэша:** Всегда убеждайся, что используется кэш на сетевом диске:
   `GRADLE_USER_HOME=/mnt/hdd/android-projects/.gradle-cache`
2. **Способ вызова:** Samba-шара может не поддерживать атрибут исполняемости (`+x`). Запускай сборку только через `bash` с явным указанием флага `--no-daemon`:
   ```bash
   GRADLE_USER_HOME=/mnt/hdd/android-projects/.gradle-cache bash gradlew assembleDebug --no-daemon
   ```
3. **Переопределение AAPT2:** Официальный `aapt2` из Google Maven скомпилирован под `x86_64` и вызывает `Exec format error` на ARM64. В `gradle.properties` обязательно должна присутствовать строка:
   `android.aapt2FromMavenOverride=/home/pi/android-sdk/build-tools/29.0.3/aapt2`
4. **Обёртка AIDL (ARM64):** AGP `8.5.2` (Gradle `8.7`, Kotlin `2.0.20`) требует `build-tools/34.0.0`, чей бинарник `aidl` собран под `x86_64`. На хосте `/home/pi/android-sdk/build-tools/34.0.0/aidl` заменён wrapper-скриптом на ARM64 `/home/pi/android-sdk/build-tools/29.0.3/aidl` (оригинал сохранён как `aidl.x86_64`). Не перезаписывать его `x86_64`-бинарем.
5. **Ограничение ОЗУ хоста:** На плате доступно 3.7 ГБ ОЗУ + 2 ГБ Swap. Всегда используй `org.gradle.daemon=false`, `-Xmx2048m` и `kotlin.compiler.execution.strategy=in-process` в `gradle.properties`.

## 3. Ограничения SDK и зависимостей (Android 10 / API 29)
- **Целевая платформа:** `compileSdk = 29`, `targetSdk = 29`, `minSdk = 24`.
- **UI-стек:** Классический Android Views (XML) + ViewBinding, без Jetpack Compose, Dagger/Hilt.
- **Совместимость библиотек:** Современные версии библиотек AndroidX (`appcompat:1.6+`, `core-ktx:1.13+`, `material:1.11+`) требуют `compileSdk 33/34+` и ломают сборку под API 29. Используй только версии, совместимые с SDK 29 (текущие: `appcompat:1.3.1`, `constraintlayout:2.0.4`, `kotlinx-coroutines-android:1.6.1`).
- **Лимит ОЗУ на ГУ:** На устройстве острый дефицит свободной RAM (<100 МБ free, активен zram). Целевой PSS лаунчера — **до 40–65 МБ**: обязателен `LruCache` для иконок (8–12 МБ) с даунскейлом битмапов и отсутствие утечек `Context`.

## 4. Контракты лаунчера и прошивки (Teyes / FYT / LSEC)
1. **Префикс пакета:** `applicationId` обязан начинаться с `com.android.launcher` (`com.android.launcher9`), иначе `services.jar` (`ActivityStarter.getLaunchStack`) отклонит запуск в стек `WINDOWING_MODE_MPIP` (`mode=6`, `force_pip=true`).
2. **Системная подпись и UID:** Сборка подписывается эталонным AOSP platform key (`/mnt/hdd/android-projects/tools/aosp-keys/platform.p12`, SHA-256 `C8:A2:E9:BC:…:2A:B8`) с `android:sharedUserId="android.uid.system"` (`uid=1000`) и белым списком `privapp-permissions-com.android.launcher9.xml`.
3. **Рендеринг `mdpi-compat` (`1dp = 1px`):** Прошивка отдаёт ресурсам приложения `density = 1.0` (`160 dpi`) при физическом экране `2000×1200`. Вёрстку и размеры в XML задавать в **`px`** (по геометрии из `launcher-re/ANALYSIS.md` §2.2), а не в `dp`/`sp`.
4. **Implicit broadcasts (Android 10):** Прошивочные и голосовые broadcasts (`com.lsec.pipdie`, `com.lsec.tyz.action.voice.launcher.nextpip`, `...fullscreen`) не доставляются в manifest-ресивер. Всегда регистрируй динамический `BroadcastReceiver` в runtime (`LauncherActivity`).

## 5. Деплой и безопасный откат на ГУ
1. **Установка и обновление:** Базовый деплой идёт через Magisk-модуль `/mnt/hdd/android-projects/magisk-launcher9.zip` (`/system/priv-app/Launcher9/Launcher9.apk`). После быстрого обновления через `adb install -r` обязательно синхронизируй APK внутри `/data/adb/modules/teyes_launcher9/system/priv-app/Launcher9/Launcher9.apk`, иначе после перезагрузки подтянется старая версия.
2. **Сброс HOME при обновлении:** После `adb install -r` поверх системного приложения Android сбрасывает домашний экран — обязательно повторно выполняй:
   `adb -s 10.8.0.3:5555 shell cmd package set-home-activity com.android.launcher9/.LauncherActivity`
3. **Запрет удаления штатного лаунчера и откат:** Категорически запрещено удалять или отключать `com.android.launcher8`. Для мгновенного отката используй:
   `adb -s 10.8.0.3:5555 shell cmd package set-home-activity com.android.launcher8/.Launcher`
