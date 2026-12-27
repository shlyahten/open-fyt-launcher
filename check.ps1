# check.ps1 — единая проверка сборки Launcher9: clean, debug/release APK, lint и unit-тесты.
#
# Пример:
#   .\check.ps1                          # быстрый инкрементальный прогон (assemble + lintRelease + testDebugUnitTest)
#   .\check.ps1 -Clean                   # полный прогон с clean (для релизной проверки)
#
# Замечания:
#   * testDebugUnitTest запускает JVM unit-тесты (LauncherPureLogicTest, LauncherRefactorTests);
#   * lintRelease должен быть зелёным (0 errors); system-права осознанно в app/lint.xml.
[CmdletBinding()]
param(
    [switch]$Clean
)

$ErrorActionPreference = 'Stop'
Set-Location $PSScriptRoot

$env:GRADLE_USER_HOME = 'D:\Development\Android\Launcher\android-projects\.gradle-cache'
$studioJbr = 'C:\Program Files\Android\Android Studio\jbr'
$fallbackJdk = 'D:\Development\Android\Launcher\tools\jdk-21'
$env:JAVA_HOME = if (Test-Path (Join-Path $studioJbr 'bin\java.exe')) { $studioJbr } else { $fallbackJdk }

$buildTools = 'C:\Users\Admin\AppData\Local\Android\Sdk\build-tools\36.0.0'
$aapt2 = Join-Path $buildTools 'aapt2.exe'
$apksignerJar = Join-Path $buildTools 'lib\apksigner.jar'

$releaseApk = 'app\build\outputs\apk\release\app-release.apk'

$gradleTasks = @('assembleDebug', 'assembleRelease', 'lintRelease', 'testDebugUnitTest')
if ($Clean) { $gradleTasks = @('clean') + $gradleTasks }
Write-Host "==> Gradle: $($gradleTasks -join ' ')"
& .\gradlew.bat @gradleTasks
if ($LASTEXITCODE -ne 0) { throw "Gradle check завершился с кодом $LASTEXITCODE" }

foreach ($apk in @('app\build\outputs\apk\debug\app-debug.apk', $releaseApk)) {
    if (-not (Test-Path $apk)) { throw "APK не найден: $apk" }
    Write-Host ('    {0} — {1:N1} МБ' -f $apk, ((Get-Item $apk).Length / 1MB))
}

Write-Host "==> aapt2 dump badging $releaseApk"
& $aapt2 dump badging $releaseApk
if ($LASTEXITCODE -ne 0) { throw "aapt2 dump badging завершился с кодом $LASTEXITCODE" }

Write-Host "==> apksigner verify --print-certs $releaseApk"
& "$env:JAVA_HOME\bin\java.exe" -jar $apksignerJar verify --print-certs $releaseApk
if ($LASTEXITCODE -ne 0) { throw "apksigner verify завершился с кодом $LASTEXITCODE" }

Write-Host 'CHECK OK'
