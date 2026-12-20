# hu-capture.ps1 — базовый срез состояния ГУ одной командой.
#
# Снимает: getprop, HOME, версии/пути APK, activity top, uiautomator, окна,
# meminfo, media_session, NLS, crash-буфер, хвост logcat -b all и скриншот.
#
# Примеры:
#   .\hu-capture.ps1                                            # 10.8.0.3:5555 -> launcher-re\session2
#   .\hu-capture.ps1 -Serial 10.8.0.3:5555 -Out D:\...\session3
#   .\hu-capture.ps1 -Serial emulator-5554 -Out ..\..\capture
[CmdletBinding()]
param(
    [string]$Serial = '10.8.0.3:5555',
    [string]$Out = 'D:\Development\Android\Launcher\launcher-re\session2'
)

$ErrorActionPreference = 'Stop'
if (Get-Variable -Name PSNativeCommandUseErrorActionPreference -ErrorAction SilentlyContinue) {
    $PSNativeCommandUseErrorActionPreference = $false
}

$dumps = Join-Path $Out 'dumps'
$logs = Join-Path $Out 'logs'
$screens = Join-Path $Out 'screens'
foreach ($dir in @($dumps, $logs, $screens)) {
    New-Item -ItemType Directory -Force -Path $dir | Out-Null
}

function Invoke-Adb {
    param([string[]]$Arguments, [switch]$AllowFailure)
    $output = & adb -s $Serial @Arguments 2>&1
    $code = $LASTEXITCODE
    if ($code -ne 0) {
        if (-not $AllowFailure) {
            throw "adb $($Arguments -join ' ') завершился с кодом $code"
        }
        $output = @($output) + "[adb exit code $code]"
    }
    return $output
}

function Save-Text {
    param([string]$Path, [string[]]$Arguments, [switch]$AllowFailure)
    try {
        (Invoke-Adb -Arguments $Arguments -AllowFailure:$AllowFailure) |
            Out-File -FilePath $Path -Encoding utf8
        Write-Host ("  {0}" -f (Split-Path $Path -Leaf))
    } catch {
        "CAPTURE FAILED: $_" | Out-File -FilePath $Path -Encoding utf8
        Write-Warning ("  {0}: {1}" -f (Split-Path $Path -Leaf), $_)
    }
}

Write-Host "==> Подключение к $Serial"
if ($Serial -notlike 'emulator-*') {
    & adb connect $Serial 2>$null | Out-Null
}
$devices = (& adb devices) -join "`n"
if ($devices -notmatch "(?m)^$([regex]::Escape($Serial))\s+device") {
    throw "Устройство $Serial недоступно (adb devices):`n$devices"
}

Write-Host '==> Свойства и идентификация'
Save-Text (Join-Path $dumps 'props.txt') @('shell', 'getprop')
Save-Text (Join-Path $dumps 'display.txt') @('shell', 'wm', 'size')
Save-Text (Join-Path $dumps 'density.txt') @('shell', 'wm', 'density')
Save-Text (Join-Path $dumps 'home.txt') @('shell', 'cmd', 'package', 'resolve-activity', '--brief',
    '-a', 'android.intent.action.MAIN', '-c', 'android.intent.category.HOME')
Save-Text (Join-Path $dumps 'paths.txt') @('shell', 'pm', 'path', 'com.android.launcher9')
Save-Text (Join-Path $dumps 'paths-launcher8.txt') @('shell', 'pm', 'path', 'com.android.launcher8') -AllowFailure
Save-Text (Join-Path $dumps 'nls.txt') @('shell', 'settings', 'get', 'secure', 'enabled_notification_listeners')

$propsPath = Join-Path $dumps 'props.txt'
$persistPath = Join-Path $dumps 'props-filtered.txt'
Get-Content $propsPath |
    Select-String -Pattern 'persist\.lsec|persist\.syu|persist\.launcher|persist\.fyt|ro\.fyt|sys\.lsec' |
    ForEach-Object { $_.Line } |
    Out-File -FilePath $persistPath -Encoding utf8
Write-Host '  props-filtered.txt'

Write-Host '==> Дампы состояния'
Save-Text (Join-Path $dumps 'activity_top.txt') @('shell', 'dumpsys', 'activity', 'top')
Save-Text (Join-Path $dumps 'windows.txt') @('shell', 'dumpsys', 'window', 'windows')
Save-Text (Join-Path $dumps 'package_launcher9.txt') @('shell', 'dumpsys', 'package', 'com.android.launcher9')
Save-Text (Join-Path $dumps 'package_launcher8.txt') @('shell', 'dumpsys', 'package', 'com.android.launcher8')
Save-Text (Join-Path $dumps 'meminfo_launcher9.txt') @('shell', 'dumpsys', 'meminfo', 'com.android.launcher9')
Save-Text (Join-Path $dumps 'meminfo_launcher8.txt') @('shell', 'dumpsys', 'meminfo', 'com.android.launcher8')
Save-Text (Join-Path $dumps 'media_session.txt') @('shell', 'dumpsys', 'media_session')

Write-Host '==> Логи'
Save-Text (Join-Path $logs 'crash.txt') @('logcat', '-d', '-b', 'crash', '-t', '400')
Save-Text (Join-Path $logs 'all-tail.txt') @('logcat', '-d', '-b', 'all', '-t', '5000')

Write-Host '==> Скриншот и uiautomator'
try {
    Invoke-Adb @('shell', 'screencap', '-p', '/sdcard/hu-capture.png') | Out-Null
    Invoke-Adb @('pull', '/sdcard/hu-capture.png', (Join-Path $screens 'home.png')) | Out-Null
    Invoke-Adb @('shell', 'rm', '/sdcard/hu-capture.png') | Out-Null
    Write-Host '  screens/home.png'
} catch {
    Write-Warning "  screencap: $_"
}
$uiDumped = $false
for ($attempt = 1; $attempt -le 3 -and -not $uiDumped; $attempt++) {
    try {
        Invoke-Adb @('shell', 'uiautomator', 'dump', '--compressed', '/sdcard/ui_home.xml') | Out-Null
        $exists = (Invoke-Adb @('shell', '[ -f /sdcard/ui_home.xml ] && echo YES') -AllowFailure) -match 'YES'
        if (-not $exists) { throw 'uiautomator не создал дамп (UI не в idle)' }
        Invoke-Adb @('pull', '/sdcard/ui_home.xml', (Join-Path $dumps 'ui_home.xml')) | Out-Null
        Invoke-Adb @('shell', 'rm', '/sdcard/ui_home.xml') | Out-Null
        $uiDumped = $true
        Write-Host '  dumps/ui_home.xml'
    } catch {
        if ($attempt -lt 3) { Start-Sleep -Seconds 2 }
        else { Write-Warning "  uiautomator: $_ (activity_top/windows уже сняты)" }
    }
}

Write-Host "`n==> Итог"
$homeActivity = (Get-Content (Join-Path $dumps 'home.txt') |
    Where-Object { $_ -match '\S+/\S+' } | Select-Object -Last 1)
if ($homeActivity) { Write-Host "HOME: $homeActivity" }

$pkg9 = Get-Content (Join-Path $dumps 'package_launcher9.txt') -Raw
if ($pkg9 -match 'versionCode=(\d+)') { Write-Host ("launcher9: versionCode={0}" -f $Matches[1]) }
if ($pkg9 -match 'versionName=([^\s]+)') { Write-Host ("launcher9: versionName={0}" -f $Matches[1]) }
if ($pkg9 -match 'codePath=([^\s]+)') { Write-Host ("launcher9: codePath={0}" -f $Matches[1]) }

$persist = (Get-Content $persistPath -Raw).Trim()
if ($persist) {
    Write-Host ('persist/ro: {0}' -f (($persist -split "`r?`n") -join '; '))
}

$mem = Get-Content (Join-Path $dumps 'meminfo_launcher9.txt') |
    Select-String -Pattern '^\s*TOTAL\s' -CaseSensitive | Select-Object -First 1
if ($mem) { Write-Host ("PSS: {0}" -f $mem.Line.Trim()) }

$crash = Get-Content (Join-Path $logs 'crash.txt') -Raw
if ($crash -match 'com\.android\.launcher9') {
    Write-Warning 'В crash-буфере есть записи по com.android.launcher9'
} else {
    Write-Host 'crash: записей по launcher9 нет'
}

Write-Host "==> Артефакты: $Out"
exit 0
