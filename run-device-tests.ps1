<#
.SYNOPSIS
Runs the Atlas instrumented tests on a connected phone through the AndroidX Test Orchestrator.

.DESCRIPTION
Each test runs in its own app process, so state left by one test (a BLE scan, an open socket,
a coroutine) cannot change the result of the next one. Unlike Gradle's connectedDebugAndroidTest,
this script installs with `adb install -r` and never uninstalls the app, so saved telemetry and
permission grants are kept.

Builds the debug and androidTest APKs, installs them, installs the orchestrator and test-services
APKs (from the Gradle cache, or Google Maven when absent), runs the suite and writes the raw
output plus a summary to device-tests-<timestamp>/ (git-ignored as evidence).

.PARAMETER Hardware
Also run the opt-in physical tests (BLE, Wi-Fi, cellular, NFC reader, orientation, locator,
storage, permission dialogs). Tests that need a tag, AirPods or the Arduino stay off unless
named with -Extra.

.PARAMETER Extra
Additional opt-in flags, e.g. -Extra atlas.arduinoHardware,atlas.nfcTag

.PARAMETER Class
Limit the run to one class or method, e.g. dev.paulinotech.atlas.CapabilityInstrumentedTest

.EXAMPLE
./run-device-tests.ps1 -Hardware
./run-device-tests.ps1 -Hardware -Extra atlas.arduinoHardware -Class dev.paulinotech.atlas.ArduinoUnoPhysicalInstrumentedTest
#>
param(
    [string]$Serial = 'adb-58270DLCQ004Q8-3o5lJj._adb-tls-connect._tcp',
    [switch]$Hardware,
    [string[]]$Extra = @(),
    [string]$Class,
    [switch]$SkipBuild
)

$ErrorActionPreference = 'Stop'
$adb = Join-Path $env:LOCALAPPDATA 'Android\Sdk\platform-tools\adb.exe'
$android = Join-Path $PSScriptRoot 'android'
$appApk = Join-Path $android 'app\build\outputs\apk\debug\app-debug.apk'
$testApk = Join-Path $android 'app\build\outputs\apk\androidTest\debug\app-debug-androidTest.apk'
$runner = 'dev.paulinotech.atlas.test/androidx.test.runner.AndroidJUnitRunner'
$evidence = Join-Path $PSScriptRoot ('device-tests-' + (Get-Date -Format 'yyyyMMdd-HHmmss'))
New-Item -ItemType Directory -Path $evidence | Out-Null

function Invoke-Adb {
    $previous = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try { $out = & $adb -s $Serial @args 2>&1 | ForEach-Object { $_.ToString() } } finally { $ErrorActionPreference = $previous }
    if ($LASTEXITCODE -ne 0) { throw "adb failed ($LASTEXITCODE): $($args -join ' ')`n$($out -join "`n")" }
    return $out
}

# Orchestrator and test-services APKs: prefer the Gradle cache, else download from Google Maven.
function Get-TestApk([string]$Group, [string]$Name, [string]$Version) {
    $cache = Join-Path $env:USERPROFILE ".gradle\caches\modules-2\files-2.1\$Group\$Name\$Version"
    $hit = Get-ChildItem -Path $cache -Recurse -Filter "$Name-$Version.apk" -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($hit) { return $hit.FullName }
    $target = Join-Path $evidence "$Name-$Version.apk"
    $url = "https://dl.google.com/android/maven2/$($Group -replace '\.', '/')/$Name/$Version/$Name-$Version.apk"
    Invoke-WebRequest -Uri $url -OutFile $target -UseBasicParsing
    return $target
}

$devices = & $adb devices
if (!($devices | Select-String -Pattern ('^' + [regex]::Escape($Serial) + '\s+device\b'))) {
    throw "Device $Serial is not connected and authorized."
}

if (!$SkipBuild) {
    Push-Location $android
    try {
        if (!$env:JAVA_HOME) { $env:JAVA_HOME = 'C:\Program Files\Android\Android Studio\jbr' }
        & .\gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest --console=plain -q
        if ($LASTEXITCODE -ne 0) { throw "Gradle build failed ($LASTEXITCODE)" }
    } finally { Pop-Location }
}

$catalog = Get-Content (Join-Path $android 'gradle\libs.versions.toml') -Raw
$orchestratorVersion = [regex]::Match($catalog, 'testOrchestrator = "([^"]+)"').Groups[1].Value
$servicesVersion = [regex]::Match($catalog, 'testServices = "([^"]+)"').Groups[1].Value
$orchestratorApk = Get-TestApk 'androidx.test' 'orchestrator' $orchestratorVersion
$servicesApk = Get-TestApk 'androidx.test.services' 'test-services' $servicesVersion

foreach ($apk in @($appApk, $testApk)) { Invoke-Adb install -r $apk | Out-Null }
# test-services must be installed with -g so its shell executor holds its permissions.
Invoke-Adb install -r -g $servicesApk | Out-Null
Invoke-Adb install -r $orchestratorApk | Out-Null

$flags = @()
if ($Hardware) {
    $flags += 'atlasAllowPermissionDialogs', 'atlas.bleHardware', 'atlas.wifiHardware', 'atlas.cellularHardware',
        'atlas.orientationHardware', 'atlas.locatorHardware', 'atlas.storageHardware', 'atlas.nfcHardware'
}
$flags += $Extra
$arguments = @('-e', 'targetInstrumentation', $runner)
foreach ($flag in $flags) { $arguments += '-e', $flag, 'true' }
if ($Class) { $arguments += '-e', 'class', $Class }

$command = 'CLASSPATH=$(pm path androidx.test.services) app_process / androidx.test.services.shellexecutor.ShellMain ' +
    'am instrument -r -w ' + ($arguments -join ' ') + ' androidx.test.orchestrator/androidx.test.orchestrator.AndroidTestOrchestrator'
$raw = Join-Path $evidence 'instrument.txt'
$previous = $ErrorActionPreference
$ErrorActionPreference = 'Continue'
& $adb -s $Serial shell $command 2>&1 | ForEach-Object { $_.ToString() } | Set-Content -LiteralPath $raw
$ErrorActionPreference = $previous

$text = Get-Content -LiteralPath $raw -Raw
$failed = [regex]::Matches($text, '(?m)^INSTRUMENTATION_STATUS: test=(\S+)\s*\r?\n(?:INSTRUMENTATION_STATUS: [^\n]*\r?\n)*?INSTRUMENTATION_STATUS_CODE: -2') |
    ForEach-Object { $_.Groups[1].Value }
$passed = ([regex]::Matches($text, '(?m)^INSTRUMENTATION_STATUS_CODE: 0\b')).Count
$failedCount = ([regex]::Matches($text, '(?m)^INSTRUMENTATION_STATUS_CODE: -2\b')).Count
$skipped = ([regex]::Matches($text, '(?m)^INSTRUMENTATION_STATUS_CODE: -3\b')).Count
$summary = @("Flags: $($flags -join ', ')", "Class: $Class", "Passed: $passed", "Failed: $failedCount", "Skipped (assumptions): $skipped")
if ($failed) { $summary += 'Failed tests:'; $summary += $failed | ForEach-Object { "  $_" } }
$summary | Set-Content -LiteralPath (Join-Path $evidence 'summary.txt')
$summary | ForEach-Object { Write-Host $_ }
Write-Host "Evidence: $evidence"
if ($failedCount -gt 0 -or $passed -eq 0) { exit 1 }
