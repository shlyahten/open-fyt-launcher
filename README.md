# open-fyt-launcher — Launcher9 (аналог штатного лаунчера Teyes CC3 / FYT)

Пакет: **`com.android.launcher9`** (`versionCode = 10`, `versionName = "0.6.2"`). Префикс `com.android.launcher*` обязателен для маршрутизации `WINDOWING_MODE_MPIP` в системном `services.jar` (см. [`../launcher-re/ANALYSIS.md`](../launcher-re/ANALYSIS.md) §3.2).

## Текущий статус (29.12.2026)
- Одноэкранная архитектура (`activity_main.xml` + `activity_launcher.xml`), Kotlin + ViewBinding + Material 3, 2 AIDL-контракта (`com.syu.ipc`) и JVM unit-тесты (`LauncherPureLogicTest`, `LauncherRefactorTests`, `AppUpdaterTest`).
- **Что нового в `v10 / 0.6.2`:**
  - **Верхняя панель (`topBar`) и калибровка:** напряжение АКБ (`FytMain.CB_VOLTAGE = 114` с поправкой `±0.1V`, по умолчанию `+0.4V`), температура CPU (`/sys/class/thermal`), занятая RAM в `%` (`/proc/meminfo`), GPS (`GnssStatus`), Wi-Fi, VPN (иконка ключа), Bluetooth и заряд BT-устройства; каждый индикатор отключается в `SettingsActivity` (при отключении опрос/подписка не запускаются).
  - **Автообновление через GitHub Releases ([`AppUpdater.kt`](app/src/main/java/com/android/launcher9/AppUpdater.kt)):** фоновая проверка раз в 12 ч (с задержкой 4 с при старте), переключатель и кнопка принудительной проверки в настройках, проверка `packageName` и SHA-256 подписи перед запуском системного установщика.
  - **Переключение на другой лаунчер без root ([`HomeSwitcher.kt`](app/src/main/java/com/android/launcher9/HomeSwitcher.kt)):** кнопка «Переключить лаунчер» в настройках (динамический поиск `CATEGORY_HOME`, смена `persist.lsec.launcher` и `ROLE_HOME`).
  - **Обучение при первом запуске ([`SpotlightScrimView.kt`](app/src/main/java/com/android/launcher9/SpotlightScrimView.kt)):** статичная подсветка кнопки настроек (без непрерывных анимаций) с подсказкой о долгом нажатии и кнопкой «Пропустить».
  - **Адаптация под `1280×720` ([`UiScale.kt`](app/src/main/java/com/android/launcher9/UiScale.kt)):** пропорциональное масштабирование интерфейса на экранах меньше `1800×1000` (без накладных расходов на `2000×1200`).
  - **Системные обои и недавние приложения:** `WallpaperStore.syncSystemWallpaperIfNeeded()` синхронизирует фон системы (`WallpaperManager`), чтобы в меню Recents отображались актуальные обои.
  - **Исправление виджета музыки:** задан `cornerRadius` для динамического градиента `musicScrim` в `M3ThemeEngine.applyMusicAccent()` (убраны чёрные уголки), кнопки поправки напряжения `−`/`+` приведены к общей M3-теме.
  - **Recovery-установщик без root/Magisk:** скрипты `lsec_updatesh` / `uninstall_lsec_updatesh` и инструкция [`dist/recovery-installer/README_INSTALL.md`](dist/recovery-installer/README_INSTALL.md).
- **Выполнены Этапы A, B, C и пост-релизные доработки (`v9 / 0.6.1`):** отключены погода, голос (`VoiceController`/`top_ll_voice`), магазин тем, `ViewPager2`/`AppWidgetHost`, удалены неиспользуемые ресурсы; проведена живая сверка и приёмка на ГУ `10.8.0.3:5555` (стоковая карточка музыки с переключением плееров в виджете через `btnCloud`, тикер прогресса, HQ-обложки, FM-радио + `fmbd`, `OnlineRadio`, `BtController`, нативный PiP камеры ЗХ через `FOURCAMERA_REAR_BROADCAST_RECV`, лента обоев, Mute через `com.syu.ms.sound cmd 0`, правый топ-бар 1-в-1 со статус-баром + вызов оверлея `com.syu.showvoldialog`, а также ярлык возврата `SwitchLauncherActivity`).
- **Развитие UI и рефакторинг под UIS7862A / Android 10 (23.12.2026):**
  - Динамическая тёмная тема Material 3 (`M3ThemeEngine`: генерация палитры с контрастом WCAG AA по доминантному цвету обоев/обложки без boxing-аллокаций `HashMap`, тематические монохромные иконки в доке и App Drawer, морфинг Play/Pause, scrubbing-перемотка прогресса).
  - Индикаторы Wi-Fi, VPN и числа спутников GPS (`GnssStatus`) в `topBar`, крупный уровень и тип сотовой сети в левой боковой панели, cold-boot пробуждение медиасессий (`MediaWakeHelper` / `MediaBrowser`).
  - Рефакторинг под ограничения платформы (<100 МБ free RAM): потоковый `ImageDecoder` (`ALLOCATOR_SOFTWARE`, `MEMORY_POLICY_LOW_RAM`) и асинхронная загрузка обоев (`applyAsync`, `trimMemory`) без `readBytes()`; `O(1)` `IconCache` без Main-thread `PackageManager` IPC с дедупликацией декода на `Dispatchers.IO`; потокобезопасный `FytModuleClient` (`unlinkToDeath`, защита `connectJob`) и атомарные `MutableStateFlow.update`; мемоизация рефлексии (`SystemProps`, `MpipController`, `RadioController`); привязка фоновых слушателей и UI-коллекторов к `onStart()`/`onStop()` с выносом keep-alive `sqlfmserver` в `App`; асинхронный `AppCatalogLoader` (`ListAdapter` + `DiffUtil`) и декомпозиция делегатов медиакарточек и ленты обоев.
- **PSS памяти на ГУ:**
  - Штатный `com.android.launcher8`: **141 200 КБ** (с 309 Views, `SwapPss 65 283 КБ`, см. `session3/stock_launcher8/l8_meminfo.txt`); базовый замер `session1` — 122 373 КБ.
  - `com.android.launcher9`: ~38.4–55.6 МБ (~147 Views, 1 Activity) в зависимости от активных карточек/обложек.

## Демо и скриншоты

![Демо работы open-fyt-launcher](docs/screenshots/demo.gif)

![Главный экран open-fyt-launcher с PiP-навигатором, обложкой трека и FM-радио](docs/screenshots/home-pip-navi.png)

*Снято на реальном ГУ Teyes CC3 (`2000×1200@160`), сборка `v10 (0.6.2)`: главный экран с живым PiP-окном Яндекс Навигатора, карточкой музыки с округлёнными углами и Material 3 прогрессом, FM-радио с логотипом станции, доком приложений и верхней панелью статуса (`14.0V`, RAM `%`, температура CPU, GPS, Wi-Fi, VPN, громкость).*

| Список приложений (7 колонок + поиск) | Выбор обоев (живая лента поверх рабочего стола) |
|---|---|
| ![Список приложений](docs/screenshots/app-drawer.png) | ![Выбор обоев](docs/screenshots/wallpaper-picker.png) |

| Настройки: навигация и индикаторы топ-бара | Настройки: док, обновления и смена лаунчера |
|---|---|
| ![Настройки Launcher9](docs/screenshots/settings.png) | ![Обновления и системный лаунчер](docs/screenshots/settings-updates.png) |

![Подсказка при первом запуске](docs/screenshots/onboarding.png)

*Обучение при первом запуске: статичная подсветка кнопки настроек слева с подсказкой о долгом нажатии.*

## Релизы и APK

Готовые подписанные release APK и recovery-архив публикуются в разделе **[GitHub Releases](https://github.com/shlyahten/open-fyt-launcher/releases)** (в сам git-репозиторий `.apk` и `.zip` не коммитятся).
Установка на ГУ без root/Magisk через `lsec6315update`: [`dist/recovery-installer/README_INSTALL.md`](dist/recovery-installer/README_INSTALL.md).

- Подпись: AOSP platform key (`SHA-256: c8a2e9bccf597c2fb6dc66bee293fc13f2fc47ec77bc6b2b0d52c11f51192ab8`), требуется `android:sharedUserId="android.uid.system"`.
- После установки поверх системного раздела обязательно вернуть HOME и системный whitelist:
  ```bash
  adb shell cmd package set-home-activity com.android.launcher9/.LauncherActivity
  adb shell su -c "setprop persist.lsec.launcher com.android.launcher9"
  adb shell input keyevent 3
  ```

---

## Стек и сборка (Windows, диск `D:`)
- **UI:** Kotlin + XML (`ConstraintLayout`) + ViewBinding + Material 3, без Compose и Dagger/Hilt.
- **SDK:** `compileSdk = 37`, `targetSdk = 34`, `minSdk = 24`. Целевое ГУ: `ums512_1h10_Natv` (UIS7862A), Android 10 (API 29), `2000×1200`, `density = 1.0` (`160 dpi`, вёрстка в `px`).
- **Инструментарий:** Gradle **9.9.4**, AGP **9.5.3**, встроенный Kotlin **2.2.10**, JDK **25** (Android Studio JBR `25.0.4`, fallback `tools/jdk-21`), Java/Kotlin target **17**.
- **Подпись:** `signingConfigs.platform` → `tools/aosp-keys/platform.p12` (AOSP platform key, SHA-256 `c8a2e9bccf597c2fb6dc66bee293fc13f2fc47ec77bc6b2b0d52c11f51192ab8`, совпадает с `com.android.launcher8`), в [`AndroidManifest.xml`](app/src/main/AndroidManifest.xml) задан `android:sharedUserId="android.uid.system"` (`uid=1000`).

Сборку и проверки запускать только с локального диска `D:` (не из UNC-шары `Z:`):

```powershell
Set-Location 'D:\Development\Android\Launcher\android-projects\my-android-app'
.\check.ps1                                        # clean + assembleDebug/Release + lintRelease + testDebugUnitTest + aapt2 + apksigner
.\deploy.ps1                                       # debug -> emulator-5554
.\deploy.ps1 -Serial 10.8.0.3:5555                 # debug -> ГУ + Magisk sync + persist.lsec.launcher + HOME
.\deploy.ps1 -Build release -Serial 10.8.0.3:5555  # release (R8) -> ГУ
.\hu-capture.ps1                                   # снятие логов, dumpsys и скриншота ГУ
```

> **Важно при запуске HOME на ГУ:** для возврата на рабочий стол использовать `input keyevent 3` (HOME), а **не** `am start -n ...` поверх активного HOME — `am start` создаёт второй экземпляр `LauncherActivity` и удваивает потребление RAM.

---

## Взаимодействие лаунчера с ГУ Teyes (сводка по итогам реверса и живой трассировки)

Подробные таблицы команд/колбэков AIDL — в [`../launcher-re/CONTRACTS_EXTENDED.md`](../launcher-re/CONTRACTS_EXTENDED.md) и [`../launcher-re/ANALYSIS.md`](../launcher-re/ANALYSIS.md). Ниже зафиксированы все механизмы взаимодействия прошивки с лаунчером, подтверждённые на ГУ `10.8.0.3:5555`.

### 1. Системная среда, роль `HOME`, меню «Тема» в `SystemUI` и возврат в `Launcher9`
- Прошивка требует `android:sharedUserId="android.uid.system"` + platform-подпись, иначе недоступны `MANAGE_ACTIVITY_STACKS`, `WRITE_SECURE_SETTINGS`, `MANAGE_ROLE_HOLDERS`, `SET_PREFERRED_APPLICATIONS` и прямые вызовы `ActivityManager`/`IActivityManager`.
- Системный whitelist `ActiveServices.lsecStartAllow()` разрешает фоновые сервисы и `NotificationListenerService` пакету из property **`persist.lsec.launcher`** (`com.android.launcher9`).
- Переключатель **«Тема»** находится в шторке `com.android.systemui` (`/fem/priv-app/SystemUI_2/SystemUI_2.apk`) как плитка **`shurtcut:theme`**: открывает жёсткий диалог `switch_theme_dialog2.xml` с 4 штатными вариантами (`gradientpurple`, `gradientblue`, `night_day`, `spro`), который переключает роль `android.app.role.HOME` обратно на системные лаунчеры (`launcher8`/`6`/`4`), делает `forceStop` конкурирующих процессов и перезапускает `SystemUI`.
- Чтобы вернуться со стокового лаунчера обратно в `Launcher9` в 1 клик без ADB, в `AndroidManifest.xml` добавлен ярлык [`SwitchLauncherActivity`](app/src/main/java/com/android/launcher9/SwitchLauncherActivity.kt) (`ACTION_MAIN` / `CATEGORY_LAUNCHER`): он выставляет `persist.lsec.launcher = com.android.launcher9`, назначает `ROLE_HOME` через `RoleManager.addRoleHolderAsUser` (с fallback на `IPackageManager.setHomeActivity`) и запускает `LauncherActivity`. В собственном App Drawer `Launcher9` пакет скрывается.

### 2. Шина FYT AIDL (`com.syu.ms`)
- Все хардварные модули работают через сервис **`com.syu.ms/app.ModuleService`** (`IRemoteModule` / `IModuleCallback`), бинд по action `.setPackage("com.syu.ms")`:
  - `com.syu.ms.main` (index `0`) — активный источник `APP_ID` (`cmd 0`, `cb 0`).
  - `com.syu.ms.radio` (index `1`) — FM/AM тюнер (`sqlfmserver` при `sys.fyt.radio_type=4`).
  - `com.syu.ms.bt` (index `2`) — Bluetooth HFP + A2DP/AVRCP (Blink stack).
  - `com.syu.ms.sound` (index `4`) — громкость MCU в шкале `0..36` и `mute`.
  - `com.syu.ms.steer` (index `10`) — таблица резистивных кнопок руля (`/data/user/0/com.syu.ms/shared_prefs/Steer.xml`).
- **Критично для AIDL:** класс `com.syu.ipc.IModuleCallback` из системного `/system/framework/framework.jar` (boot classpath) определяет единственный метод **`update(int, int[], float[], String[])`**. Реализация в APK и правила `proguard-rules.pro` обязаны сохранять точное имя и сигнатуру `update`.

### 3. PiP-окно (`WINDOWING_MODE_MPIP = 6`)
- Кастомный патч `services.jar` направляет Activity в PiP-стек (`mWindowingMode=6`), только если:
  1. вызывающий пакет начинается с **`com.android.launcher*`** (`com.android.launcher8`, `com.android.launcher9`);
  2. задан целевой пакет в property **`persist.launcher.packagename`** (например `ru.yandex.yandexnavi`);
  3. задана геометрия **`sys.lsec.pip_rect="822 126 1966 814"`** (`1144×688 px`, соответствует `iv_pip_temp` / `pipContainer`);
  4. `Intent` содержит extra **`force_pip=true`** (`ActivityTaskManager` логирует `forcePip true`).
- Управление видимостью стека выполняется через скрытые методы `ActivityManager` / `IActivityManager`: **`setPinnedStackVisible(boolean)`** / **`setMpipVisible(boolean)`** (на холодном старте нельзя доверять `isStackVisible()`, так как система может считать пустой стек «видимым»; автозапуск PiP откладывается после layout ~400 мс).
- Прошивочные broadcast-ы PiP (**`com.lsec.pipdie`**, **`com.lsec.tyz.action.voice.launcher.nextpip`**, **`...fullscreen`**) на Android 10 не доставляются в manifest-ресивер — регистрируются динамически в `App.onCreate()` с `RECEIVER_EXPORTED` (один раз на процесс).
- **Поведение камеры в PiP (сток):** в `launcher8` переключение из камеры (`com.syu.rearcamera/com.syu.fourcamera.act.ActFourCamera`) обратно в навигатор сопровождается `WindowUtil.removePip` + `forceStopPackage("com.syu.rearcamera")` перед запуском `NavigatorActivity` с `force_pip=true`.

### 4. FM/AM-радио (`sqlfmserver`) и логотипы станций
- На текущем ГУ `sys.fyt.radio_type = 4` (драйвер `sqlfmserver`).
- **Остановка радио:** `com.syu.ms.radio cmd 25` (`[0]`/`[2]`) на `sqlfmserver` **не** выключает звук самостоятельно; реальное `sqlfm : powerDown` и `closeDev` происходят только при сбросе источника **`MAIN cmd 0 [0]`** (`APP_ID_NULL = 0`).
- **Названия и логотипы станций:** хранятся не только в `content://com.syu.radio/station`, но и в локальном каталоге **`/storage/emulated/0/fmbd/fmbd.txt`** (формат записей `<id>,<city>,<url>,<name>,<freq>|...`) + растровые иконки **`<id>.bmp`** (например `99.bmp` для `101.40` Эльдорадио).
- Открытие карточки FM в стоке запускает `com.syu.radio/.Launch -> .act.ActRadio`.

### 5. Онлайн-радио (`com.syu.onlineradio`)
- Взаимодействие идёт через broadcast-ы с `setPackage("com.syu.onlineradio")`:
  - входящие (`EXPORTED` в `App.onCreate()`): **`com.syu.onlineradio.data`** (фактические extras на ГУ: **`name`**, **`logo`** CDN PNG + fallback ключи) и **`com.syu.onlineradio.message`** (extra **`message`**: **`PlayStart`**, **`PlayEnd`**, `Pause`…);
  - управляющие: `com.syu.onlineradio.prev`, `com.syu.onlineradio.playpause`, `com.syu.onlineradio.next`.
- **Важный системный конфликт:** UI `com.syu.onlineradio/.MainActivity` держит сервис `fmbd.FmbdService`. При включении FM-радио (`APP_ID=1`) **`com.syu.ms` принудительно завершает `com.syu.onlineradio`** (`Force stopping com.syu.onlineradio`). Поэтому после работы FM-радио broadcast-ы в `com.syu.onlineradio` не оживят плеер без повторного запуска `com.syu.onlineradio/.MainActivity`.

### 6. Bluetooth-аудио (`com.syu.ms.bt`, стек Blink)
- Проверенные на живом подключении (`Redmi Turbo 3`) индексы `register(cb, code, 1)` (в ранней реверс-таблице были перепутаны):
  - `0` → `String` название трека (`title`);
  - `1` → `String` исполнитель (`artist`);
  - `2` → `Int` длительность трека **в миллисекундах**;
  - `6` → `String` MAC удалённого телефона;
  - `7` → `String` имя телефона (`deviceName`);
  - `13` → `Int` статус воспроизведения A2DP;
  - `28` → `Int` текущая позиция трека **в миллисекундах** (`20` / `21` — fallback длительности в сек / остаток в мс; `34` — состояние A2DP).
- Команды транспорта: `cmd 0` (play/pause), `cmd 1` (next), `cmd 2` (prev). При управлении BT источником выставляется `MAIN APP_ID = 3`.

### 7. Музыкальная карточка, уведомления и ретрансляция в `SystemUI`
- **Две шины метаданных:**
  1. **Шина `com.fyt.car.MusicService` (`MusicReceiverService`):** сторонний системный агрегатор **`ru.fytmods.widgetupdater`** (подписан **не** platform-ключом!) вызывает `startService` с actions `com.fyt.launcher.music`, `com.fyt.launcher.spotify.music`, `com.fyt.launcher.spotify.musicPkg` (`play_state`, `title`, `play_artist`, `play_album`, `play_cur`, `play_total`, `play_path`), а `SystemUI`/FYT шлёт статусы `com.fyt.launcher.systemui.{signal,weather,wifi,bt,bt.battery}`. Сервис в манифесте обязан быть **`exported="true"` без `signature`-permission** (иначе `SecurityException`), защищаясь белым списком actions, и обязан ретранслировать полученные `Intent` в `com.android.systemui` (`sendBroadcast(...).setPackage("com.android.systemui")`).
  2. **`NotificationListenerService` + `MediaSessionManager` (`LauncherNotificationListener`):** для прямой работы с `Spotify`, `Яндекс.Музыкой`, `Poweramp` и др. `NlsActivator` записывает `pkg/cls` в `Settings.Secure.ENABLED_NOTIFICATION_LISTENERS` **строго без суффикса `:0`**. Картинка `Notification.EXTRA_LARGE_ICON` может приходить и как `Bitmap`, и как `Icon`. Для Poweramp дополнительно слушается `com.maxmpz.audioplayer.TRACK_CHANGED`.
- Поддерживается интерактивная scrubbing-перемотка прогресса (`musicProgress`) и cold-boot пробуждение медиасессий плееров через `MediaWakeHelper` (`MediaBrowser` / `MEDIA_BUTTON`).
- При запуске FM-радио аудиофокус/источник останавливает фоновое воспроизведение музыкальных плееров; при управлении музыкой лаунчер переводит `APP_ID` с `RADIO` (1) на `MEDIA_USB1` (8) и шлёт `KeyEvent.KEYCODE_MEDIA_*` через `AudioManager.dispatchMediaKeyEvent`.

### 8. Громкость и кнопки руля (`SWC`)
- **Громкость, топ-бар и боковая панель:** на штатном `launcher8` иконка громкости/стрелка в статус-баре вызывает `Launcher.onClick` → broadcast `"com.syu.showvoldialog"` в `com.android.systemui` (системный оверлей громкости `(1800,90)(224x640)`, `ty=SYSTEM_ERROR`) и изменяет `AudioService` / `com.syu.ms.sound` (`0..36`, mute `cb 13`). Также система рассылает `com.syu.voldialogshow`. В `Launcher9` правый верхний блок (`topBar`, высота `100px`, дата `32px`, капсула громкости с контурным динамиком и кружком `54×54px`) выровнен 1-в-1 со статус-баром ГУ (`status_bar_tzy_h.xml`); тап по пилюле (`btnVolumeMute`) переключает Mute, а тап по стрелке (`tvVolumeArrow`) или долгий тап вызывает `"com.syu.showvoldialog"`. Дополнительно в `topBar` отображаются индикаторы Wi-Fi, VPN и числа спутников GPS (`GnssStatus`), а в левой боковой панели — крупный уровень сигнала и тип сотовой сети (`2G`/`3G`/`4G`/`5G`); все слушатели привязаны к `onStart()`/`onStop()` с Binder-опросами вне Main-потока.
- **Кнопки руля (`SWC`):** резистивные кнопки настраиваются системной утилитой «Обучение руля» в `/data/user/0/com.syu.ms/shared_prefs/Steer.xml` (на данном ГУ: `"63":87` Next, `"64":88` Prev, `"65":85` Play/Pause).
  - **Аппаратная особенность прошивки:** при активном FM-радио (`APP_ID=1`) модуль `com.syu.ms` (`Ld/a;.h`) перехватывает `keyCode = 85` внутри себя как `84 → Radio.search(2)` (**seek**, автопоиск следующей станции) и **не доставляет** `KEYCODE_MEDIA_PLAY_PAUSE` лаунчеру. Это одинаково воспроизводится на стоковом `launcher8` и на `Launcher9`. Стрелки `87`/`88` переключают пресеты/станции штатно.

### 9. Док, App Drawer, Настройки и Обои
- **Настройки ГУ:** иконка шестерёнки запускает `com.syu.settings/.MainActivity` (перенаправляется в `.set.act.ActSet`).
- **Док:** в `launcher8` редактируется системным overlay-диалогом (`Sys2008`, `ChangeDefApp`) в JSON-преф `launcherdefAppKey`; drawer — `AppsCustomizePagedView` (`3×4` + DVR/PiP иконки).
- **Обои:** в `launcher8` долгий тап меняет встроенный градиентный фон (ключ `gradientpurple` в `com.android.launcher8.prefs.xml`), не трогая системные живые обои Android.

---

## Сверка паритета `Launcher9` ↔ штатный `launcher8`

Проверка проведена по исходникам [`com.android.launcher9`](app/src/main/java/com/android/launcher9) (14.12.2026) и живым замерам на ГУ `session3`:

| Область | Реализация в `Launcher9` | Статус паритета и отличия |
|---|---|---|
| Пакет, подпись, UID, `persist.lsec.launcher`, возврат на `HOME` | `com.android.launcher9`, `platform.p12`, `uid=1000`, DPI `1.0` + `SwitchLauncherActivity` (`ROLE_HOME` + `persist.lsec.launcher`) | **Полный паритет** (`MpipController`, `SwitchLauncherActivity`, `AndroidManifest.xml`, `deploy.ps1`) |
| `WINDOWING_MODE_MPIP` (`map`/`navi`/автостарт/`nextpip`/`fullscreen`) | `MpipController` + `PipUiDelegate` + `App.onCreate()` + `PixelCopy` в `ivPipTemp` | **Аналогично** (добавлена защита холодного старта 400 мс и `AUTO_PIP_RETRY_MS`) |
| PiP-слот камеры (`com.syu.rearcamera`) | `PipSlots.Slot.DVR` + `MpipController.setCameraPipVisible()` через нативный broadcast `FOURCAMERA_REAR_BROADCAST_RECV` (`KEY_TYPE=10000`, `SHOW=true/false`, `POS_X/Y/W/H` в `BOTTOM\|LEFT`, `KEY_TYPE=10002` для fullscreen) | **Полный паритет в `0.6.1`:** чистое видео с камеры + спидометр + `⤢` прямо в рамке PiP `[822,126][1966,814]`, автоскрытие под диалогами/drawer/при уходе с HOME без убийства записи |
| FM/AM-радио (`sqlfmserver`, стоп, логотипы `fmbd`, кэш станции) | `RadioController` + `RadioLogoRepository` + `RadioCardsDelegate.toggleRadioSource()` (`APP_ID -> 0`) | **Подтверждено на ГУ** (`sqlfm: powerDown`, `Эльдорадио 101.40`, `Авторадио 88.40`) |
| Онлайн-радио (`com.syu.onlineradio`) | `OnlineRadioController` + `cardRadioOnline` (`FM ↔ Online`) + проверка `isServiceAlive()` | **Подтверждено на ГУ** |
| Bluetooth-аудио (`rl_btav` / `cardBtAv`) | `BtController` + `BtAudioCardDelegate` + управление `cmd 0..2`, `APP_ID=3` | **Подтверждено на ГУ** (`Redmi Turbo 3`) |
| Музыка (`rl_music` / `MusicService` / `NLS` / `SystemUI` relay) | `btnCloud` → переключение плеера в виджете через `MediaSessionManager` / `MEDIA_BUTTON`, таймер прогресса `effectivePositionMs`, scrubbing-перемотка (`musicProgress`), cold-boot пробуждение через `MediaWakeHelper` (`MediaBrowser`), HQ-обложки (`MediaMetadata` `ALBUM_ART` / `ALBUM_ART_URI` / `spotify:image:` + iTunes HD fallback без перезаписи более мелкой Notification-иконкой) | **Обновлено в `0.6.1`:** переключение без открытия плеера во весь экран, тикер времени и scrubbing без `widgetupdater`, пробуждение сессий после холодного старта |
| Громкость, Mute и правый статус-бар | `SoundController` (`0..36`, cb `13`, Mute через `cmd 0 [-3/-4/-5]`) + `TopBarDelegate` + `topBar` (`100px`) 1-в-1 с `status_bar_tzy_h.xml` + индикаторы Wi-Fi, VPN, GPS (`GnssStatus`) и сотовой сети в боковой панели | **Полный паритет:** тап по пилюле переключает Mute (`cmd 0 [-3/-4/-5]`), стрелка `⌄` открывает штатный оверлей `com.android.systemui` через `"com.syu.showvoldialog"` (`(1800,90)(224×640)`), живые индикаторы сети/VPN/GPS с жизненным циклом `onStart()`/`onStop()` |
| Кнопки руля `SWC` | `MediaCardsDelegate.handleSwcKey()` + `LauncherActivity.dispatchKeyEvent()` | **Аналогично:** перехват `85` в `seek` при FM делает сам `com.syu.ms` (одинаково со стоком), `87`/`88` и `ONLINE_RADIO` поддержаны |
| Настройки ГУ | `DockDrawerDelegate`: тап → `com.syu.settings`, долгий тап → `Launcher9` `SettingsActivity` | **Полный паритет** + свои настройки PiP/дока |
| Док и Все приложения | `DockPrefs` (добавление/удаление/замена/перемещение/PiP) + 7-колоночный `AppDrawerAdapter` с поиском (собственный `pkg` скрыт) | **Улучшено относительно стока** (вместо 3×4 drawer и системного `Sys2008` `ChangeDefApp`); ярлык `SwitchLauncherActivity` виден сторонним лаунчерам |
| Обои и подавление PiP под оверлеями | `WallpaperStore` + нижняя горизонтальная лента `wallpaperPanel` (в стиле Android picker) + `UiUtils.showDialogSafely()` (`hidePipForModal`/`restorePipAfterModal`) | **Обновлено в `0.6.0`:** живая лента обоев без перекрытия окном PiP; PiP автоматически скрывается под любыми диалогами и пикером |

---

## Архитектура `Launcher9`

| Модуль | Назначение |
|---|---|
| `App.kt`, `ServiceLocator.kt` | Process-level регистрация динамических ресиверов (`PipCommandReceiver`, `com.syu.onlineradio.*`), удержание keep-alive `sqlfmserver` (`observeRadioKeepAlive`) при `APP_ID == RADIO` и синглтоны контроллеров (`IconCache`, `MpipController`, `RadioController`, `OnlineRadioController`, `SoundController`, `SourceController`, `BtController`) |
| `LauncherActivity.kt`, `SwitchLauncherActivity.kt`, `PipUiDelegate.kt`, `DockDrawerDelegate.kt`, `WallpaperPickerDelegate.kt`, `TopBarDelegate.kt`, `UiUtils.kt` | Главный экран `2000×1200`, возврат `ROLE_HOME`, топ-бар и боковая панель статуса (Wi-Fi/VPN/GPS/сотовая сеть/громкость + `com.syu.showvoldialog`), док и 7-кол. App Drawer, лента обоев (`ListAdapter` + `DiffUtil`), PiP-слоты/`PixelCopy` и безопасные модальные диалоги (`WeakReference`-хуки для `LauncherActivity`) |
| `MediaCardsDelegate.kt`, `BtAudioCardDelegate.kt`, `RadioCardsDelegate.kt`, `MediaWakeHelper.kt` | Координатор медиакарточек (музыка со scrubbing-перемоткой, выбор плеера, SWC), делегаты карточек Bluetooth A2DP и FM/Online-радио, cold-boot пробуждение медиасессий (`MediaBrowser`) |
| `SettingsActivity.kt` | Настройки лаунчера: PiP-пакеты и слоты, автозапуск PiP, тематические иконки, экспорт/сброс дока |
| `MpipController.kt`, `PipSlots.kt`, `PipEvents.kt`, `PipCommandReceiver.kt`, `BootReceiver.kt`, `SystemProps.kt` | `WINDOWING_MODE_MPIP` (`mode=6`, `[822,126][1966,814]`), нативный PiP камеры (`FOURCAMERA_REAR_BROADCAST_RECV`), мемоизированная рефлексия, автозапуск PiP (400 мс cold-start), `nextpip`, `fullscreen`, `pipdie` |
| `FytModuleClient.kt`, `RadioController.kt`, `RadioLogoRepository.kt`, `OnlineRadioController.kt`, `SoundController.kt`, `SourceController.kt`, `BtController.kt`, `FytContracts.kt` | Синхронизированный AIDL-клиент (`IRemoteModule`/`IModuleCallback.update`, `unlinkToDeath`) и контроллеры радио (`fmbd` + `content://com.syu.radio/station`), звука `0..36`, MAIN `APP_ID`, BT A2DP и `OnlineRadio` на атомарном `MutableStateFlow.update` |
| `MusicReceiverService.kt`, `LauncherNotificationListener.kt`, `ArtworkLoader.kt`, `MediaState.kt` | Шина `com.fyt.launcher.music` + ретрансляция в `SystemUI`, `MediaSession` через `NotificationListenerService` + `NlsActivator` (без `:0`), `LruCache` обложек `8 МБ` (`ARGB_8888`, `504×688`) |
| `M3ThemeEngine.kt`, `WallpaperStore.kt`, `AppCatalogLoader.kt`, `DockPrefs.kt`, `AppDrawerAdapter.kt`, `IconCache.kt`, `SystemUiState.kt` | Динамическая тёмная палитра Material 3 (WCAG AA), обои (`ImageDecoder` `LOW_RAM` на API 28+, `applyAsync`, `trimMemory`), кэширующий IO-загрузчик каталога приложений (`PACKAGE_*` / `LOCALE_CHANGED`), док, адаптер App Drawer, `O(1)` кэш иконок `8 МБ` с дедупликацией декода |

---

## Откат на штатный лаунчер
```powershell
adb -s 10.8.0.3:5555 shell cmd package set-home-activity com.android.launcher8/.Launcher
adb -s 10.8.0.3:5555 shell su -c "setprop persist.lsec.launcher com.android.launcher8"
adb -s 10.8.0.3:5555 shell input keyevent 3
```
Категорически запрещено удалять или отключать `com.android.launcher8`.

---

## Статус сборки `v10 (0.6.2)` (29.12.2026)
Исправлены чёрные уголки у музыкального виджета (`cornerRadius` на `musicScrim`), добавлены автообновление через GitHub Releases (`AppUpdater`), переключение `HOME`-лаунчера без root (`HomeSwitcher`), обучение при первом запуске (`SpotlightScrimView`), индикаторы напряжения АКБ (`CB_VOLTAGE=114`), температуры CPU и RAM (`%`) с отключаемыми переключателями в настройках, синхронизация системных обоев для Recents, масштабирование `UiScale` для `1280×720` и recovery-установщик для систем без root/Magisk. Проверено на ГУ `10.8.0.3:5555` (`35/35` JVM unit-тестов, `lintVitalRelease` OK, подпись AOSP platform key).
