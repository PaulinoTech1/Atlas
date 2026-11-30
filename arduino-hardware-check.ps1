<#
.SYNOPSIS
Hardware check for the Atlas Arduino Uno R3 expansion.

.DESCRIPTION
1. Compiles android/firmware/atlas_uno_r3 with the bundled arduino-cli (installs the
   arduino:avr core on first use) and records flash and RAM use.
2. Finds an Uno on this PC's USB ports (VID 2341/2A03), or uses -Port.
3. Optionally flashes the firmware (-Upload).
4. Talks to the board at 115200 8N1 with read-only commands only: PING, INFO, ADC, DIG.
   Nothing drives a pin, writes EEPROM or sounds the buzzer.

Evidence goes to hardware-check-arduino-<timestamp>/ (git-ignored).
Exit codes: 0 pass, 1 fail, 2 firmware builds but no board is attached.

The on-phone half of this check is ArduinoUnoPhysicalInstrumentedTest
(-e atlas.arduinoHardware true), run with the board on the Pixel's USB-C OTG port.

.EXAMPLE
./arduino-hardware-check.ps1                 # build check, then test a connected board
./arduino-hardware-check.ps1 -Upload         # flash the firmware first
./arduino-hardware-check.ps1 -CompileOnly    # firmware build check only
#>
param(
    [string]$Port,
    [switch]$Upload,
    [switch]$CompileOnly
)

$ErrorActionPreference = 'Stop'
$cli = Join-Path $PSScriptRoot 'android\firmware\tools\arduino-cli.exe'
$sketch = Join-Path $PSScriptRoot 'android\firmware\atlas_uno_r3'
$fqbn = 'arduino:avr:uno'
$unoVids = @('0x2341', '0x2a03')
$unoPids = @('0x0043', '0x0001', '0x0243')
$evidence = Join-Path $PSScriptRoot ('hardware-check-arduino-' + (Get-Date -Format 'yyyyMMdd-HHmmss'))
New-Item -ItemType Directory -Path $evidence | Out-Null
$results = New-Object System.Collections.Generic.List[string]
$failures = 0

function Write-Result([string]$Line) {
    $results.Add($Line)
    Write-Host $Line
}
function Save-Results([string]$Verdict) {
    $results.Add("VERDICT: $Verdict")
    $results | Set-Content -LiteralPath (Join-Path $evidence 'result.txt')
    Write-Host "VERDICT: $Verdict. Evidence: $evidence"
}

# arduino-cli writes progress to stderr. Under PowerShell 5.1 with ErrorActionPreference=Stop
# that becomes a terminating error, so capture both streams as plain text instead.
function Invoke-ArduinoCli {
    $previous = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try {
        $out = & $cli @args 2>&1 | ForEach-Object { $_.ToString() }
    } finally {
        $ErrorActionPreference = $previous
    }
    return [pscustomobject]@{ ExitCode = $LASTEXITCODE; Output = ($out -join "`n") }
}

if (!(Test-Path -LiteralPath $cli)) { throw "arduino-cli not found at $cli" }
Write-Result ("arduino-cli: " + (Invoke-ArduinoCli version).Output.Trim())

# 1. Firmware build check.
$cores = Invoke-ArduinoCli core list
if ($cores.Output -notmatch '(?m)^arduino:avr\s') {
    Write-Result 'Installing arduino:avr core (first run only)...'
    $null = Invoke-ArduinoCli core update-index
    $install = Invoke-ArduinoCli core install arduino:avr
    if ($install.ExitCode -ne 0) { Write-Result $install.Output; Save-Results 'FAIL'; exit 1 }
}
$buildDir = Join-Path $evidence 'build'
$compile = Invoke-ArduinoCli compile --fqbn $fqbn --output-dir $buildDir $sketch
$compile.Output | Set-Content -LiteralPath (Join-Path $evidence 'compile.txt')
if ($compile.ExitCode -ne 0) {
    Write-Result 'FAIL firmware compile (see compile.txt)'
    Save-Results 'FAIL'
    exit 1
}
foreach ($line in ($compile.Output -split "`n" | Where-Object { $_ -match 'Sketch uses|Global variables use' })) {
    Write-Result ("PASS compile: " + $line.Trim())
}
if ($CompileOnly) { Save-Results 'PASS (compile only)'; exit 0 }

# 2. Find the board.
if (!$Port) {
    $list = Invoke-ArduinoCli board list --format json
    $json = $list.Output | ConvertFrom-Json
    $detected = if ($json.detected_ports) { $json.detected_ports } else { $json }
    foreach ($entry in $detected) {
        $props = $entry.port.properties
        $isUnoId = $props -and ($unoVids -contains ([string]$props.vid).ToLower()) -and ($unoPids -contains ([string]$props.pid).ToLower())
        $isUnoFqbn = @($entry.matching_boards | Where-Object { $_.fqbn -eq $fqbn }).Count -gt 0
        if ($entry.port.protocol -eq 'serial' -and ($isUnoId -or $isUnoFqbn)) { $Port = $entry.port.address; break }
    }
}
if (!$Port) {
    Write-Result 'NO BOARD: firmware builds, but no Arduino Uno is attached to this PC. Plug it in, or pass -Port COMx.'
    Save-Results 'NO BOARD'
    exit 2
}
Write-Result "Board port: $Port"

# 3. Optional flash.
if ($Upload) {
    $up = Invoke-ArduinoCli upload -p $Port --fqbn $fqbn --input-dir $buildDir
    $up.Output | Set-Content -LiteralPath (Join-Path $evidence 'upload.txt')
    if ($up.ExitCode -ne 0) { Write-Result 'FAIL upload (see upload.txt)'; Save-Results 'FAIL'; exit 1 }
    Write-Result 'PASS upload'
}

# 4. Read-only protocol checks.
$serial = New-Object System.IO.Ports.SerialPort $Port, 115200, ([System.IO.Ports.Parity]::None), 8, ([System.IO.Ports.StopBits]::One)
$serial.NewLine = "`n"
$serial.ReadTimeout = 250
$serial.DtrEnable = $true   # opening the port resets the Uno, as the Arduino IDE does

function Read-LineStartingWith([string]$Prefix, [int]$TimeoutMs) {
    $deadline = [DateTime]::UtcNow.AddMilliseconds($TimeoutMs)
    while ([DateTime]::UtcNow -lt $deadline) {
        try { $line = $serial.ReadLine().Trim() } catch [System.TimeoutException] { continue }
        if ($line.StartsWith($Prefix)) { return $line }
    }
    return $null
}
function Send-Command([string]$Command, [string]$Prefix) {
    $serial.DiscardInBuffer()
    $serial.WriteLine($Command)
    return Read-LineStartingWith $Prefix 2500
}
function Get-KeyValues([string]$Line) {
    $map = @{}
    foreach ($token in ($Line -split '\s+' | Select-Object -Skip 1)) {
        $parts = $token -split '=', 2
        if ($parts.Count -eq 2) { $map[$parts[0]] = $parts[1] }
    }
    return $map
}
function Test-Check([bool]$Condition, [string]$Pass, [string]$Fail) {
    if ($Condition) { Write-Result "PASS $Pass" } else { Write-Result "FAIL $Fail"; $script:failures++ }
}

try {
    $serial.Open()
    $ready = Read-LineStartingWith 'READY ATLAS-UNO-R3' 4000
    Test-Check ($null -ne $ready) "boot banner: $ready" 'no READY banner within 4 s after reset (is the Atlas firmware flashed? try -Upload)'

    $pingMs = @()
    for ($i = 0; $i -lt 5; $i++) {
        $watch = [System.Diagnostics.Stopwatch]::StartNew()
        $pong = Send-Command 'PING' 'PONG'
        $watch.Stop()
        if ($pong -eq 'PONG ATLAS-UNO-R3 v2.0') { $pingMs += $watch.Elapsed.TotalMilliseconds }
    }
    $sortedPing = $pingMs | Sort-Object
    $medianPing = if ($sortedPing) { [math]::Round($sortedPing[[int]($sortedPing.Count / 2)], 1) } else { $null }
    Test-Check ($pingMs.Count -eq 5) "PING 5/5 replies, median $medianPing ms" "PING answered $($pingMs.Count)/5 with 'PONG ATLAS-UNO-R3 v2.0'"

    $infoLine = Send-Command 'INFO' 'INFO '
    $info = if ($infoLine) { Get-KeyValues $infoLine } else { @{} }
    Test-Check ($info['board'] -eq 'UNO_R3' -and $info['mcu'] -eq 'ATmega328P' -and $info['fw'] -eq '2.0.0') "INFO $infoLine" "INFO identity mismatch: '$infoLine'"
    $vcc = 0
    $vccOk = [int]::TryParse([string]$info['vcc_mv'], [ref]$vcc)
    # The internal bandgap reference is accurate to about +/-10 %, so the 5 V bound is loose.
    Test-Check ($vccOk -and $vcc -ge 4300 -and $vcc -le 5600) "supply $vcc mV" "supply '$($info['vcc_mv'])' mV outside 4300..5600 (USB power or cable problem)"

    $adcLine = Send-Command 'ADC' 'ADC '
    $adc = if ($adcLine) { Get-KeyValues $adcLine } else { @{} }
    $channelsOk = $true
    foreach ($ch in 0..5) {
        $mv = 0
        if (!([int]::TryParse([string]$adc["A$ch"], [ref]$mv)) -or $mv -lt 0 -or $mv -gt ($vcc + 50)) { $channelsOk = $false }
    }
    Test-Check $channelsOk "ADC $adcLine" "ADC channels missing or out of range: '$adcLine'"

    $digLine = Send-Command 'DIG' 'DIG '
    $dig = if ($digLine) { Get-KeyValues $digLine } else { @{} }
    $pinsOk = @(2..13 | Where-Object { $dig["D$_"] -eq '0' -or $dig["D$_"] -eq '1' }).Count -eq 12
    Test-Check $pinsOk "DIG $digLine" "DIG did not report D2..D13: '$digLine'"
} catch {
    Write-Result "FAIL serial: $($_.Exception.Message)"
    $failures++
} finally {
    if ($serial.IsOpen) { $serial.Close() }
}

if ($failures -eq 0) { Save-Results 'PASS'; exit 0 }
Save-Results "FAIL ($failures)"
exit 1
