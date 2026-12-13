# deploy.ps1 — сборка и установка Launcher9 на локальный эмулятор или реальное ГУ.
#
# Примеры:
#   .\deploy.ps1                          # debug -> эмулятор emulator-5554
#   .\deploy.ps1 -Serial 10.8.0.3:5555    # debug -> ГУ Teyes
#   .\deploy.ps1 -Build release -Serial 10.8.0.3:5555
#   .\deploy.ps1 -SkipBuild               # только установка уже собранного APK
[CmdletBinding()]
param(
    [string]$Serial = 'emulator-5554',
    [ValidateSet('debug', 'release')][string]$Build = 'debug',
    [switch]$SkipBuild
)

$ErrorActionPreference = 'Stop'
Set-Location $PSScriptRoot

$env:GRADLE_USER_HOME = 'D:\Development\Android\Launcher\android-projects\.gradle-cache'
$studioJbr = 'C:\Program Files\Android\Android Studio\jbr'
$fallbackJdk = 'D:\Development\Android\Launcher\tools\jdk-21'
$env:JAVA_HOME = if (Test-Path (Join-Path $studioJbr 'bin\java.exe')) { $studioJbr } else { $fallbackJdk }

$apk = "app\build\outputs\apk\$Build\app-$Build.apk"
$task = if ($Build -eq 'release') { 'assembleRelease' } else { 'assembleDebug' }

function Invoke-Adb {
    & adb -s $Serial @args
    if ($LASTEXITCODE -ne 0) { throw "adb $($args -join ' ') завершился с кодом $LASTEXITCODE" }
}

if (-not $SkipBuild) {
    Write-Host "==> Сборка $task"
    & .\gradlew.bat $task --no-daemon
    if ($LASTEXITCODE -ne 0) { throw "Gradle $task завершился с ошибкой" }
}

if (-not (Test-Path $apk)) { throw "APK не найден: $apk" }

Write-Host "==> Подключение к $Serial"
if ($Serial -notlike 'emulator-*') { & adb connect $Serial 2>$null | Out-Null }
$deviceList = (& adb devices) -join "`n"
if ($deviceList -notmatch "(?m)^$([regex]::Escape($Serial))\s+device") {
    throw "Устройство $Serial недоступно (adb devices):`n$deviceList"
}

Write-Host "==> Установка $apk ($Build)"
Invoke-Adb install -r $apk

if ($Serial -notlike 'emulator-*') {
    Write-Host "==> Синхронизация Magisk-модуля"
    $magiskApk = '/data/adb/modules/teyes_launcher9/system/priv-app/Launcher9/Launcher9.apk'
    Invoke-Adb push $apk /data/local/tmp/Launcher9.apk
    Invoke-Adb shell su -c "cp /data/local/tmp/Launcher9.apk $magiskApk && chmod 644 $magiskApk && rm /data/local/tmp/Launcher9.apk"

    Write-Host "==> Системный whitelist сервисов (persist.lsec.launcher)"
    & adb -s $Serial shell su -c "setprop persist.lsec.launcher com.android.launcher9" | Out-Null
    & adb -s $Serial shell getprop persist.lsec.launcher
}

Write-Host "==> HOME -> com.android.launcher9"
Invoke-Adb shell cmd package set-home-activity com.android.launcher9/.LauncherActivity
Invoke-Adb shell am start -n com.android.launcher9/.LauncherActivity
Start-Sleep -Seconds 3

Write-Host "==> Проверка"
& adb -s $Serial shell "pidof com.android.launcher9" | ForEach-Object { "PID: $_" }
& adb -s $Serial shell "dumpsys meminfo com.android.launcher9 | grep -E 'TOTAL'"
$crashes = & adb -s $Serial logcat -d -b crash -t 200
if ($crashes -match 'com\.android\.launcher9') { Write-Warning "В crash-буфере есть записи по launcher9" }

Write-Host "==> Готово ($Build, $Serial)"
