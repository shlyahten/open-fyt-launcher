# Установка и удаление open-fyt-launcher (Launcher9) без root/Magisk через `lsec6315update`

Этот способ работает **на стоковых магнитолах без root и Magisk** — штатный загрузчик обновлений FYT (`lsec6315update`) сам выполняет скрипт с системными правами.

## 1. Совместимость
- **Поддерживаются:** ГУ на платформе **FYT UIS7862 / UIS7862S (`UMS512`, `arm64-v8a`)**, **Android 10 (API 29)**:
  - **Teyes CC3 2K** (`2000×1200`) — эталонная вёрстка 1-в-1;
  - **Teyes CC3** (`1280×720`) — автоматическое пропорциональное масштабирование `UiScale`;
  - **Teyes CC2+**, **Teyes SPRO+**, **Kingbeats K2+** (`1280×720`) — та же платформа UIS7862 / Android 10 (если установлена прошивка 7862).
- **НЕ гарантируется / не поддерживается:** старые **CC2 / SPRO без `+`** (Intel `SC9853i`, Android 8.1, другой загрузчик `lsec6521update`), а также устройства на других платформах (TS10, MTK, Topway и т.д.).
- **Важно про ключ подписи:** APK подписан эталонным AOSP platform key (`SHA-256: c8a2e9bc…92ab8`). Если на вашем ГУ прошивка переподписана другим ключом (редкость для FYT/Teyes), `uid=1000` не выдастся.

## 2. Подготовка флешки для установки (FAT32, root/Magisk НЕ нужны)
> В архив намеренно **не включён** проприетарный бинарник `lsec6315update`, потому что свежие прошивки FYT проверяют дату сборщика (`new emmc! pls use lsec6315update file after [date]`). Возьмите файл **`lsec6315update`** из архива **вашей текущей (или более свежей) прошивки**.

Структура корня USB-флешки (отформатированной в **FAT32**):
```text
/ (корень флешки FAT32)
├── lsec6315update                                      <-- взять из вашей прошивки UIS7862
└── lsec_updatesh/
    ├── 7862lsec.sh                                     <-- из этого архива (Unix LF)
    ├── Launcher9/
    │   └── Launcher9.apk                               <-- из этого архива (release, platform key)
    └── permissions/
        └── privapp-permissions-com.android.launcher9.xml
```

- Скрипт `lsec_updatesh/7862lsec.sh` **не удаляет** данные пользователя и **не трогает** штатный `com.android.launcher8`.
- Он копирует APK в `/oem/priv-app/Launcher9/` (либо `/system/priv-app/Launcher9/`, если `/oem` недоступен для записи), добавляет whitelist разрешений в `etc/permissions/`, чистит кэш только для `Launcher9` и выставляет `persist.lsec.launcher=com.android.launcher9`.

## 3. Установка на ГУ (без root/Magisk)
1. Вставьте флешку в USB-порт магнитолы (при включённом зажигании/АСС).
2. Штатный загрузчик обнаружит `lsec6315update` и запустит обновление (либо покажет окно подтверждения — нажмите Start/OK).
3. Дождитесь завершения скрипта и перезагрузки (лог запишется в `lsec_updatesh/install_launcher9.log` на флешке).
4. **Извлеките флешку**, когда система попросит или после перезагрузки.

## 4. Первый запуск и настройка (без root/Magisk)
1. После перезагрузки откройте список приложений и запустите ярлык **Launcher9** (`SwitchLauncherActivity`) — он автоматически пропишет `persist.lsec.launcher=com.android.launcher9`, переключит `HOME` и откроет новый рабочий стол.
2. При необходимости выдайте разрешения через обычные **Настройки Android**:
   - **Доступ к уведомлениям** → включите `Launcher9` (для обложек/треков и перемотки);
   - **Приложения → Launcher9 → Разрешения** → разрешите **Местоположение** (счётчик спутников GPS) и **Телефон** (тип сети `4G`/`3G`/`H+` в боковой панели).
3. В настройках Launcher9 (долгий тап по пустому месту → «Настройки»):
   - Выберите нужный навигатор (PiP);
   - Включите/отключите ненужные индикаторы верхней панели (АКБ, RAM%, температура CPU, GPS, Wi-Fi, VPN, BT);
   - При необходимости откалибруйте **поправку напряжения АКБ** (`±0.1V`, по умолчанию `+0.4V`).

## 5. Временный возврат на штатный лаунчер (без удаления)
Штатный `com.android.launcher8` остаётся в системе. Чтобы просто переключиться обратно:
- **Без root:** Настройки Android → Приложения → Приложения по умолчанию → Главный экран → выберите штатный лаунчер.
- **Через ADB (опционально):**
  ```sh
  cmd package set-home-activity com.android.launcher8/.Launcher
  setprop persist.lsec.launcher com.android.launcher8
  input keyevent 3
  ```

## 6. Полное удаление Launcher9

### Вариант А — без root/Magisk (через флешку и `lsec6315update`)
1. Сначала в **Настройках Android → Приложения по умолчанию → Главный экран** переключитесь на штатный лаунчер.
2. На FAT32-флешке создайте чистую папку `lsec_updatesh/` (удалив старый скрипт установки) и положите в неё **только файл `7862lsec.sh` из папки `uninstall_lsec_updatesh/`** этого архива:
   ```text
   / (корень флешки FAT32)
   ├── lsec6315update             <-- тот же файл из вашей прошивки UIS7862
   └── lsec_updatesh/
       └── 7862lsec.sh            <-- взять из uninstall_lsec_updatesh/7862lsec.sh
   ```
3. Вставьте флешку в магнитолу, дождитесь выполнения скрипта и перезагрузки (лог запишется в `lsec_updatesh/uninstall_launcher9.log`).
4. Извлеките флешку. Скрипт удалит APK, whitelist прав и данные `com.android.launcher9`, а `persist.lsec.launcher` вернёт на `com.android.launcher8`.

### Вариант Б — если есть root (через терминал/ADB, опционально)
```sh
cmd package set-home-activity com.android.launcher8/.Launcher
setprop persist.lsec.launcher com.android.launcher8
rm -rf /oem/priv-app/Launcher9 /oem/etc/permissions/privapp-permissions-com.android.launcher9.xml
rm -rf /system/priv-app/Launcher9 /system/etc/permissions/privapp-permissions-com.android.launcher9.xml
rm -rf /data/data/com.android.launcher9 /data/user/0/com.android.launcher9
```
(и перезагрузите ГУ).
