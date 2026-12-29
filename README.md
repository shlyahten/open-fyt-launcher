# open-fyt-launcher (Launcher9)

[![GitHub Release](https://img.shields.io/github/v/release/shlyahten/open-fyt-launcher?label=release)](https://github.com/shlyahten/open-fyt-launcher/releases/latest)
[![Downloads](https://img.shields.io/github/downloads/shlyahten/open-fyt-launcher/total?label=downloads)](https://github.com/shlyahten/open-fyt-launcher/releases)
[![Platform](https://img.shields.io/badge/Android-10%20(API%2029)%20%7C%20min%2024-3DDC84?logo=android&logoColor=white)](https://github.com/shlyahten/open-fyt-launcher/releases/latest)
[![Screens](https://img.shields.io/badge/Screens-2000%C3%971200%20%7C%201280%C3%97720-blue)](#поддерживаемые-платформы-и-требования)

Лёгкий, быстрый и современный лаунчер в стиле **Material 3 Expressive** для головных устройств **Teyes / FYT** (`UIS7862`, `UIS8581A / SC9863`, `SC9853i`, `SP7731E / UIS8141E`).

Полноценная замена штатного `com.android.launcher8` с сохранением нативной интеграции с **PiP-навигатором**, **камерой ЗХ**, **FM/Online-радио**, **Bluetooth A2DP**, **кнопками руля (SWC)** и **системным оверлеем громкости** — но в **2.5–3.5× легче по памяти** и без лишнего балласта.

---

## Оглавление

- [Почему Launcher9 лучше штатного](#почему-launcher9-лучше-штатного)
- [Основные возможности](#основные-возможности)
- [Демо и скриншоты](#демо-и-скриншоты)
- [Поддерживаемые платформы и требования](#поддерживаемые-платформы-и-требования)
- [Быстрая установка и удаление](#быстрая-установка-и-удаление)
  - [Файлы в релизе](#файлы-в-релизе)
  - [Способ 1. USB / Recovery без root (рекомендуемый)](#способ-1-usb--recovery-без-root-рекомендуемый)
  - [Способ 2. Magisk-модуль](#способ-2-magisk-модуль)
  - [Способ 3. Отдельный APK + ADB](#способ-3-отдельный-apk--adb)
  - [Удаление и откат на штатный лаунчер](#удаление-и-откат-на-штатный-лаунчер)
- [Частые вопросы и особенности](#частые-вопросы-и-особенности)
- [Технические детали и архитектура (для разработчиков)](#технические-детали-и-архитектура-для-разработчиков)

---

## Почему Launcher9 лучше штатного

| Параметр | Штатный `com.android.launcher8` | **Launcher9 (`com.android.launcher9`)** |
|---|---|---|
| Потребление ОЗУ (PSS на ГУ) | ~**122–141 МБ** (`SwapPss` ~65 МБ) | ~**38–56 МБ** |
| Количество View на экране | ~309 Views | ~**147 Views** (1 экран, без лишней вложенности) |
| Лишние модули (погода, голос, магазин тем, виджет-хост) | Встроены и едят память | **Полностью вырезаны** |
| Дизайн и темизация | Фиксированные старые градиенты | **Material 3 Expressive** + автопалитра из обоев и обложки трека (WCAG AA) |
| Поддержка `1280×720` и `2000×1200` | Отдельные сборки / обрезки | **Один APK** с автоматическим масштабированием (`UiScale`) |
| Список приложений | Устаревшая сетка `3×4` без поиска | **7 колонок + мгновенный поиск**, закрепление в док и назначение в PiP |
| Выбор обоев | Отдельный экран со старыми фонами | **Живая лента поверх рабочего стола** + свои фото + синхронизация с Recents |
| Автообновления | Нет | **GitHub Releases** с проверкой подписи SHA-256 и окном «Что нового» |
| Переключение на другой лаунчер | Через системную шторку / ADB | **В 1 клик из настроек** (без root) + ярлык возврата из любого лаунчера |
| Безопасность для прошивки | — | Штатный `com.android.launcher8` **не удаляется** и всегда доступен для отката |

---

## Основные возможности

- **Нативное окно PiP (`WINDOWING_MODE_MPIP`)**
  - Живой запуск Яндекс Навигатора или любого другого выбранного приложения в рамке PiP с автозапуском при возврате на `HOME`.
  - Настраиваемые слоты меню PiP (`Карта`, `Drive`, `LMT`, `DVR`, `PIP`).
  - Нативный PiP камеры заднего хода (`com.syu.rearcamera`) прямо внутри окна с автоматическим скрытием под диалогами и App Drawer (без остановки записи).
- **Медиа, радио и Bluetooth**
  - Карточка музыки с HQ-обложками, адаптивной подсветкой, живым таймером, интерактивной **перемоткой касанием/сдвигом**, морфингом кнопки Play/Pause и волнистым M3-индикатором прогресса.
  - Переключение активного плеера прямо из виджета (`btnCloud`: Яндекс Музыка, Spotify, Poweramp, штатный плеер) без разворачивания на весь экран.
  - **FM/AM-радио** (`sqlfmserver`) с подгрузкой названий и логотипов станций из `/storage/emulated/0/fmbd/`.
  - **Онлайн-радио** (`com.syu.onlineradio`) с переключением `FM ↔ Online`.
  - **Bluetooth-аудио** (Blink A2DP/AVRCP) с метаданными трека, именем телефона и прогрессом.
  - Поддержка кнопок руля (**SWC**) и автопробуждение медиасессий после холодного старта.
- **Информативная верхняя панель (`topBar`) и боковая панель**
  - Выровненный со статус-баром ГУ блок громкости (тап по капсуле — Mute, тап по стрелке — штатный оверлей громкости `SystemUI`).
  - Индикаторы: **напряжение АКБ** (с калибровкой `±0.1V`, по умолчанию `+0.4V`), **температура CPU**, **занятая RAM (%)**, **GPS** (активно/видно спутников), **Wi-Fi**, **VPN** (иконка ключа), **Bluetooth** и заряд BT-устройства.
  - Каждый индикатор отключается в настройках — отключённые датчики полностью останавливают опрос и подписки.
  - В левой панели — часы, крупный уровень и тип сотовой сети (`2G`/`3G`/`4G`/`5G`), быстрый доступ к приложениям, настройкам, меню PiP и навигатору.
- **Интерфейс, обои и док**
  - Динамическая тёмная тема Material 3 Expressive по доминантному цвету обоев и отдельный акцент под обложку трека/логотип радиостанции.
  - Опциональная единая подложка иконок на главном экране.
  - Настраиваемый док приложений (добавление, удаление, замена, перемещение, экспорт/сброс в настройках).
  - Нижняя лента обоев с поддержкой пользовательских изображений и синхронизацией системного фона (корректное отображение в меню недавних приложений).
  - Статичное обучение при первом запуске (подсказка о долгом нажатии на кнопку настроек).
- **Обновления и переключение лаунчера**
  - Встроенное автообновление из **GitHub Releases** (проверка раз в 12 часов и вручную в настройках, проверка `packageName` и SHA-256 подписи APK).
  - Компактное окно **«Что нового»** при первом запуске после обновления (показывается поверх PiP; на чистой установке не мешает обучению).
  - Переключение домашнего экрана на любой установленный лаунчер без root прямо из настроек и ярлык возврата `SwitchLauncherActivity`.
- **Автоматическая адаптация под экраны**
  - На `2000×1200` работает без масштабирования (fast-path, 0% накладных расходов).
  - На `1280×720` (и других меньших ландшафтных панелях) пропорционально масштабирует вёрстку, шрифты, иконки и геометрию PiP **один раз при запуске** — без нагрузки на GPU/композитор.

---

## Демо и скриншоты

![Демо работы open-fyt-launcher](docs/screenshots/demo.gif)

![Главный экран open-fyt-launcher с PiP-навигатором, обложкой трека и FM-радио](docs/screenshots/home-pip-navi.png)

*Главный экран на реальном ГУ Teyes CC3 (`2000×1200@160`): живое PiP-окно Яндекс Навигатора, карточка музыки с округлёнными углами и волнистым Material 3 прогрессом, FM-радио с логотипом станции, док приложений и верхняя панель статуса (`14.0V`, RAM `%`, температура CPU, GPS, Wi-Fi, VPN, громкость).*

| Список приложений (7 колонок + поиск) | Выбор обоев (живая лента поверх рабочего стола) |
|---|---|
| ![Список приложений](docs/screenshots/app-drawer.png) | ![Выбор обоев](docs/screenshots/wallpaper-picker.png) |

| Настройки: навигация и индикаторы топ-бара | Настройки: док, обновления и смена лаунчера |
|---|---|
| ![Настройки Launcher9](docs/screenshots/settings.png) | ![Обновления и системный лаунчер](docs/screenshots/settings-updates.png) |

![Подсказка при первом запуске](docs/screenshots/onboarding.png)

*Обучение при первом запуске: статичная подсветка кнопки настроек слева с подсказкой о долгом нажатии.*

---

## Поддерживаемые платформы и требования

- **Платформы FYT (готовые загрузчики включены в универсальные ZIP):**
  - `UIS7862 / UMS512` (`lsec6315update`) — проверено на живом Teyes CC3 (Android 10 / API 29)
  - `UIS8581A / SC9863` (`lsec6316update`)
  - `SC9853i` (`lsec6521update`)
  - `SP7731E / UIS8141E` (`lsec6523update`)
- **Экраны:** `2000×1200` (эталон) и `1280×720` (автоматическое масштабирование, один APK).
- **Системная подпись:** APK подписан эталонным AOSP platform key (`SHA-256: c8a2e9bc…92ab8`) и использует `android:sharedUserId="android.uid.system"` (`uid=1000`). Если на конкретной прошивке вендор заменил ключ подписи, система не примет `sharedUserId="android.uid.system"`.

---

## Быстрая установка и удаление

Все готовые файлы скачиваются со страницы **[GitHub Releases (latest)](https://github.com/shlyahten/open-fyt-launcher/releases/latest)**.

### Файлы в релизе

| Файл | Назначение |
|---|---|
| `open-fyt-launcher-universal-install-vX.Y.Z.zip` | **Установка без root/Magisk** с FAT32-флешки (включает загрузчики `lsec6315/6316/6521/6523update`) |
| `open-fyt-launcher-magisk-vX.Y.Z.zip` | **Установка модулем Magisk** (`id=teyes_launcher9`) |
| `Launcher9-vX.Y.Z-release.apk` | Отдельный подписанный release APK (для обновления или установки через ADB) |
| `open-fyt-launcher-universal-uninstall-vX.Y.Z.zip` | **Удаление и откат** без root/Magisk с FAT32-флешки (сразу с загрузчиками) |

---

### Способ 1. USB / Recovery без root (рекомендуемый)

Подходит для большинства ГУ FYT **без root и Magisk**. Штатный `com.android.launcher8` **не удаляется**.

1. Скачайте `open-fyt-launcher-universal-install-vX.Y.Z.zip` из [последнего релиза](https://github.com/shlyahten/open-fyt-launcher/releases/latest).
2. Распакуйте **содержимое** архива в корень USB-флешки, отформатированной в **FAT32**.
3. Отключите все остальные USB-устройства от магнитолы.
4. Вставьте флешку в ГУ и дождитесь автоматической перезагрузки в режим обновления.
5. После появления зелёной надписи **«Update success! Pls remove device»** подождите 5 секунд и вытащите флешку.
6. После загрузки системы запустите ярлык **Launcher9** — он переключит домашний экран и `persist.lsec.launcher` на себя.

> Лог установки сохраняется на флешке в файле `lsec_updatesh/install_launcher9.log`.

---

### Способ 2. Magisk-модуль

Если на ГУ уже установлен Magisk:

1. Скачайте `open-fyt-launcher-magisk-vX.Y.Z.zip` из [последнего релиза](https://github.com/shlyahten/open-fyt-launcher/releases/latest).
2. Откройте **Magisk → Модули → Установить из хранилища** и выберите скачанный архив.
3. Перезагрузите ГУ.
4. Запустите ярлык **Launcher9**, чтобы назначить его домашним экраном.

Модуль ставится в `/system/priv-app/Launcher9/`, добавляет белый список разрешений `privapp-permissions-com.android.launcher9.xml` и выставляет `persist.lsec.launcher = com.android.launcher9` через `service.sh`.

---

### Способ 3. Отдельный APK + ADB

Если нужно обновить уже установленный Launcher9 или поставить его вручную через ADB:

```bash
adb install -r -t Launcher9-vX.Y.Z-release.apk
adb shell pm grant com.android.launcher9 android.permission.ACCESS_FINE_LOCATION
adb shell pm grant com.android.launcher9 android.permission.READ_PHONE_STATE
adb shell cmd package set-home-activity com.android.launcher9/.LauncherActivity
adb shell su -c "setprop persist.lsec.launcher com.android.launcher9"
adb shell input keyevent 3
```

> **Важно:** для возврата на рабочий стол через ADB используйте `input keyevent 3` (HOME), а не `am start -n ...` поверх активного HOME — `am start` создаёт второй экземпляр `LauncherActivity` и увеличивает потребление RAM.

---

### Удаление и откат на штатный лаунчер

**Временный откат (без удаления Launcher9):**
- Из настроек Launcher9: удерживайте кнопку настроек слева → **«Системный лаунчер» → «Переключить лаунчер»**.
- Из шторки уведомлений ГУ: плитка **«Тема»** переключит `HOME` обратно на штатный лаунчер.
- Вернуться обратно в любой момент можно тапом по ярлыку **Launcher9** в меню приложений.

**Полное удаление без root/Magisk (с флешки):**
1. Скачайте `open-fyt-launcher-universal-uninstall-vX.Y.Z.zip` из [последнего релиза](https://github.com/shlyahten/open-fyt-launcher/releases/latest).
2. Распакуйте содержимое в корень FAT32-флешки и выполните те же шаги, что и при установке.
3. После перезагрузки система вернётся к штатному лаунчеру, а `persist.lsec.launcher` восстановится на `com.android.launcher8`.

**Полное удаление через Magisk:** отключите или удалите модуль **Launcher9** в Magisk Manager и перезагрузите ГУ.

**Быстрый откат через ADB:**
```bash
adb shell cmd package set-home-activity com.android.launcher8/.Launcher
adb shell su -c "setprop persist.lsec.launcher com.android.launcher8"
adb shell input keyevent 3
```

---

## Частые вопросы и особенности

- **Как открыть настройки самого Launcher9?**
  **Удерживайте** кнопку с шестерёнкой слева (короткое нажатие открывает системные настройки магнитолы).
- **Почему при активном FM-радио кнопка Play/Pause на руле переключает станцию?**
  Это аппаратная особенность прошивки `com.syu.ms`: при `APP_ID=1` (радио) модуль перехватывает `keyCode = 85` внутри себя и запускает автопоиск следующей станции (`seek`). Аналогично работает и на штатном `launcher8`. Стрелки `Prev`/`Next` работают штатно.
- **Почему не показалось окно «Что нового» при первой установке?**
  Окно changelog появляется только **после обновления** со старой версии на новую. На чистой установке показывается только обучение.
- **Нужен ли отдельный APK для `1280×720`?**
  Нет, используется один и тот же APK — пропорции подстраиваются автоматически при первом запуске на устройстве.
- **Можно ли удалять штатный `com.android.launcher8`?**
  Нет, категорически не рекомендуется — это гарантированный безопасный откат при любых экспериментах.

---

<details>
<summary><b>Технические детали и архитектура (для разработчиков)</b></summary>

### Системные контракты FYT / Teyes (Android 10 / API 29)
- **Пакет и права:** `applicationId = "com.android.launcher9"`, префикс `com.android.launcher*` обязателен для маршрутизации `WINDOWING_MODE_MPIP` (`mode=6`) в `services.jar`. Подпись `AOSP platform key` (`app/signing/platform.p12`) + `android:sharedUserId="android.uid.system"` (`uid=1000`) + `privapp-permissions-com.android.launcher9.xml`. Для обхода `ActiveServices.lsecStartAllow()` требуется `persist.lsec.launcher = com.android.launcher9`.
- **Шина `com.syu.ms` (AIDL):** сервис `com.syu.ms/app.ModuleService` (`main=0`, `radio=1`, `bt=2`, `sound=4`, `steer=10`). Класс `com.syu.ipc.IModuleCallback` из системного `framework.jar` требует точного имени метода **`update(int, int[], float[], String[])`** (защищено R8 keep-правилами).
- **PiP (`WINDOWING_MODE_MPIP = 6`):** задаётся `persist.launcher.packagename`, `sys.lsec.pip_rect="822 126 1966 814"` (масштабируется через `UiScale.scaledPipRectString()`), extra `force_pip=true`. Видимость управляется скрытыми методами `setPinnedStackVisible` / `setMpipVisible`. Камера ЗХ (`com.syu.rearcamera`) встраивается через нативный broadcast `FOURCAMERA_REAR_BROADCAST_RECV`.
- **FM-радио (`sqlfmserver`):** реальный `powerDown` происходит при сбросе `MAIN cmd 0 [0]` (`APP_ID_NULL`); названия и логотипы станций читаются из `/storage/emulated/0/fmbd/fmbd.txt` и `<id>.bmp`. При уходе с `RADIO` на сторонний плеер источник сбрасывается в `0`, чтобы `com.syu.ms` не запускал штатный `com.syu.music`.
- **Онлайн-радио (`com.syu.onlineradio`):** broadcast-ы `com.syu.onlineradio.data` / `.message` (динамическая регистрация `EXPORTED` в `App.onCreate()`). При включении FM-радио `com.syu.ms` принудительно завершает `com.syu.onlineradio`.
- **Bluetooth (`com.syu.ms.bt`, стек Blink):** коды `0` (title), `1` (artist), `2` (duration ms), `6` (MAC), `7` (deviceName), `13` (A2DP state), `28` (position ms); команды `cmd 0` (play/pause), `cmd 1` (next), `cmd 2` (prev), `MAIN APP_ID=3`.
- **Музыка и уведомления:** `MusicReceiverService` (`com.fyt.car.MusicService`, `exported="true"` без `signature`-permission для совместимости с `ru.fytmods.widgetupdater`, ретранслирует в `com.android.systemui`) + `LauncherNotificationListener` (`ENABLED_NOTIFICATION_LISTENERS` строго без `:0`).
- **Напряжение АКБ:** `FytMain.CB_VOLTAGE = 114` (сырое целое в десятых долях вольта, поправка калибровки по умолчанию `+0.4V`, как в `SystemUI_2`).
- **Громкость и `topBar`:** шкала MCU `0..36`, Mute `cmd 0 [-3/-4/-5]`, оверлей громкости вызывается broadcast-ом `"com.syu.showvoldialog"` в `com.android.systemui`.
- **Рендеринг `mdpi-compat` (`1dp = 1px`):** прошивка отдаёт `density = 1.0` (`160 dpi`). Размеры в XML задаются в `px`; `IconCache` загружает иконки через `getDrawableForDensity(..., DENSITY_XXXHIGH, null)`.

### Архитектура модулей

| Модуль | Назначение |
|---|---|
| `App.kt`, `ServiceLocator.kt` | Process-level ресиверы (`PipCommandReceiver`, `com.syu.onlineradio.*`), keep-alive `sqlfmserver` (`observeRadioKeepAlive`) и синглтоны контроллеров |
| `LauncherActivity.kt`, `SwitchLauncherActivity.kt`, `HomeSwitcher.kt`, `PipUiDelegate.kt`, `DockDrawerDelegate.kt`, `WallpaperPickerDelegate.kt`, `TopBarDelegate.kt`, `UiUtils.kt` | Координатор главного экрана, смена `ROLE_HOME`, верхняя и боковая панели статуса, док, 7-колоночный App Drawer, живая лента обоев, PiP-слоты и безопасные модальные диалоги (`WeakReference`-хуки) |
| `MediaCardsDelegate.kt`, `BtAudioCardDelegate.kt`, `RadioCardsDelegate.kt`, `MediaWakeHelper.kt` | Медиакарточки (музыка со scrubbing-перемоткой, выбор плеера, SWC), BT A2DP, FM/Online-радио и cold-boot пробуждение медиасессий |
| `SettingsActivity.kt`, `AppUpdater.kt`, `ChangelogDialog.kt`, `SpotlightScrimView.kt` | Настройки PiP/дока/индикаторов, автообновление через GitHub Releases (SHA-256), окно changelog из `assets/changelog.txt` и обучение первого запуска |
| `MpipController.kt`, `PipSlots.kt`, `PipEvents.kt`, `PipCommandReceiver.kt`, `BootReceiver.kt`, `SystemProps.kt` | Управление `WINDOWING_MODE_MPIP`, нативный PiP камеры, мемоизированная рефлексия и автозапуск |
| `FytModuleClient.kt`, `RadioController.kt`, `RadioLogoRepository.kt`, `OnlineRadioController.kt`, `SoundController.kt`, `SourceController.kt`, `BtController.kt`, `FytContracts.kt` | Потокобезопасный AIDL-клиент (`unlinkToDeath`, `MutableStateFlow.update`) и контроллеры аппаратных модулей FYT |
| `MusicReceiverService.kt`, `LauncherNotificationListener.kt`, `ArtworkLoader.kt`, `MediaState.kt` | Шина `com.fyt.launcher.music`, `MediaSession`/`NLS` и `LruCache` обложек (`8 МБ`) |
| `M3ThemeEngine.kt`, `WallpaperStore.kt`, `UiScale.kt`, `AppCatalogLoader.kt`, `DockPrefs.kt`, `AppDrawerAdapter.kt`, `IconCache.kt`, `SystemUiState.kt` | Динамическая тема Material 3, обои (`ImageDecoder LOW_RAM` + `WallpaperManager` sync), масштабирование `1280×720`, кэши иконок (`8 МБ`) и каталога приложений |

### Автоматическая публикация релизов (CI/CD)
- **PR в `main`** (`.github/workflows/ci.yml`): проверяет `assembleDebug`, `lintRelease`, `testDebugUnitTest`, `assembleRelease` и сборку всех ZIP-артефактов.
- **Push / merge в `main`** (`.github/workflows/release.yml`): автоматически поднимает версию по Conventional Commits (`BREAKING`/`!:` → major, `feat:` → minor, остальное → patch) и `versionCode + 1`, генерирует changelog для GitHub Release и `app/src/main/assets/changelog.txt`, собирает все 4 артефакта (`scripts/build-release-artifacts.sh`) с SHA-256 и публикует релиз.

</details>
