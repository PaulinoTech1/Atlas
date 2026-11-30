param(
    [string]$Serial = 'adb-58270DLCQ004Q8-3o5lJj._adb-tls-connect._tcp',
    [switch]$CleanReplace
)

$ErrorActionPreference = 'Stop'
$sdk = Join-Path $env:LOCALAPPDATA 'Android\Sdk'
$adb = Join-Path $sdk 'platform-tools\adb.exe'
$apksigner = Join-Path $sdk 'build-tools\36.0.0\apksigner.bat'
$aapt = Join-Path $sdk 'build-tools\36.0.0\aapt.exe'
$package = 'dev.paulinotech.atlas'
$apk = Join-Path $PSScriptRoot 'android\app\build\outputs\apk\debug\app-debug.apk'
$evidence = Join-Path $PSScriptRoot ('hardware-check-' + (Get-Date -Format 'yyyyMMdd-HHmmss'))
New-Item -ItemType Directory -Path $evidence | Out-Null

function Invoke-Adb {
    # adb writes progress lines (e.g. "1 file pulled") to stderr. Under PowerShell 5.1 with
    # ErrorActionPreference=Stop those lines become terminating errors, so capture them as plain text.
    $previousPreference = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try {
        $result = & $adb -s $Serial @args 2>&1 | ForEach-Object { $_.ToString() }
    } finally {
        $ErrorActionPreference = $previousPreference
    }
    if ($LASTEXITCODE -ne 0) { throw "ADB failed: $($args -join ' ')" }
    return $result
}

if (!(Test-Path -LiteralPath $adb) -or !(Test-Path -LiteralPath $apksigner) -or !(Test-Path -LiteralPath $aapt)) {
    throw 'Android SDK adb, apksigner, or aapt is unavailable.'
}

# apksigner runs on the JVM and prints harmless warnings to stderr (e.g. "restricted method" notices).
# Under Windows PowerShell 5.1 those become terminating NativeCommandError records, so run it through
# cmd.exe with stderr discarded and read only the signer digest from stdout.
function Get-SignerDigest([string]$Path) {
    $out = cmd /c "`"$apksigner`" verify --print-certs `"$Path`" 2>nul"
    if ($LASTEXITCODE -ne 0) { return $null }
    $line = $out | Where-Object { $_ -match 'Signer #1 certificate SHA-256 digest:' } | Select-Object -First 1
    if (!$line) { return $null }
    return ([string]$line).Split(':')[-1].Trim()
}
$devices = & $adb devices -l
if ($LASTEXITCODE -ne 0 -or !($devices | Select-String -Pattern ('^' + [regex]::Escape($Serial) + '\s+device\b'))) {
    throw "Target device $Serial is not connected and authorized."
}
$model = (Invoke-Adb shell getprop ro.product.model | Out-String).Trim()
$deviceSerial = (Invoke-Adb shell getprop ro.serialno | Out-String).Trim()
if ($model -ne 'Pixel 10 Pro XL' -or $deviceSerial -ne '58270DLCQ004Q8') {
    throw "Unexpected target: model=$model serial=$deviceSerial"
}

& (Join-Path $PSScriptRoot 'build-local.ps1')
if ($LASTEXITCODE -ne 0 -or !(Test-Path -LiteralPath $apk)) { throw 'Build or unit tests failed; no install attempted.' }
$localSigner = Get-SignerDigest $apk
if (!$localSigner) { throw 'Cannot verify APK signer.' }
$badging = & $aapt dump badging $apk
if ($LASTEXITCODE -ne 0 -or !($badging | Select-String -SimpleMatch "package: name='$package'")) {
    throw "Built APK is not $package."
}
# `pm path` exits 1 when the package is absent, so query it without Invoke-Adb's exit-code check.
$installedPath = (& $adb -s $Serial shell pm path $package 2>$null | Select-Object -First 1 | Out-String).Trim()
$firstInstall = !$installedPath.StartsWith('package:')
$signerMismatch = $false
if ($firstInstall) {
    Write-Host "$package is not installed yet; performing a first install (no existing data at risk)."
} else {
    $installedApk = Join-Path $evidence 'installed-base.apk'
    Invoke-Adb pull $installedPath.Substring(8) $installedApk | Out-Null
    $installedSigner = Get-SignerDigest $installedApk
    if (!$installedSigner) { throw 'Cannot verify the installed APK signer.' }
    $signerMismatch = $localSigner -ne $installedSigner
    if ($signerMismatch -and !$CleanReplace) {
        throw "Signer mismatch; no install attempted. Local=$localSigner Installed=$installedSigner. Evidence: $evidence"
    }
}

if ($firstInstall) {
    Invoke-Adb install $apk | Out-Null
} elseif ($signerMismatch) {
    Write-Host "Removing $package and its local data before installing the verified APK."
    Invoke-Adb uninstall $package | Out-Null
    try {
        Invoke-Adb install $apk | Out-Null
    } catch {
        throw "Atlas was removed but the new APK failed to install. The old APK is at $installedApk. $($_.Exception.Message)"
    }
} else {
    Invoke-Adb install -r $apk | Out-Null
}
$packageInfo = Invoke-Adb shell dumpsys package $package
$packageInfo | Set-Content -LiteralPath (Join-Path $evidence 'package-after.txt')
Invoke-Adb shell am start -n "$package/.MainActivity" | Out-Null
$appProcessId = ''
for ($attempt = 0; $attempt -lt 20 -and !$appProcessId; $attempt++) {
    # pidof exits 1 until the first launch has created the app process.
    $appProcessId = (& $adb -s $Serial shell pidof $package | Out-String).Trim()
    if (!$appProcessId) { Start-Sleep -Milliseconds 500 }
}
if (!$appProcessId) { throw "Installed package did not launch. Evidence: $evidence" }
@("Device: $model ($deviceSerial)", "Package: $package", "Signer SHA-256: $localSigner", "APK SHA-256: $((Get-FileHash -LiteralPath $apk -Algorithm SHA256).Hash)", "Launch PID: $appProcessId") |
    Set-Content -LiteralPath (Join-Path $evidence 'result.txt')
Write-Host "Installed and launched $package. Evidence: $evidence"
