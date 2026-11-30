package dev.paulinotech.atlas.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import dev.paulinotech.atlas.security.AtlasSecurityGuards
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import dev.paulinotech.atlas.acquisition.lab.HardwareLabUiState
import dev.paulinotech.atlas.acquisition.lab.HardwareLabViewModel
import dev.paulinotech.atlas.security.AtlasBiometricGate

@Composable
fun ArduinoUnoExtensionCard(vm: HardwareLabViewModel, state: HardwareLabUiState) {
    val uno = state.arduino
    var tab by rememberSaveable { mutableStateOf("Scope") }
    var selectedPin by rememberSaveable { mutableIntStateOf(13) }
    var pwmPin by rememberSaveable { mutableIntStateOf(9) }
    var pwmDuty by rememberSaveable { mutableFloatStateOf(128f) }
    var toneHzText by rememberSaveable { mutableStateOf("1000") }
    var logicTrigMode by rememberSaveable { mutableIntStateOf(0) } // 0=Now, 1=Rise, 2=Fall
    var logicTrigPin by rememberSaveable { mutableIntStateOf(2) }
    var logicDelayUs by rememberSaveable { mutableIntStateOf(0) }
    var eepromInput by remember { mutableStateOf("") } // RAM-only so secrets never enter savedInstanceState Bundle!
    var rawCmd by rememberSaveable { mutableStateOf("INFO") }
    var vaultGateMsg by remember { mutableStateOf<String?>(null) }
    val ctx = LocalContext.current

    // Dynamic FLAG_SECURE (ref-counted) while decrypted Arduino EEPROM secret is shown on screen
    val showEepromPlaintext = uno.eepromDecryptedText != null
    DisposableEffect(showEepromPlaintext) {
        var cur: Context? = ctx
        while (cur is ContextWrapper && cur !is Activity) cur = cur.baseContext
        val window = (cur as? Activity)?.window
        AtlasSecurityGuards.setSecureWindowToken(window, "arduino", showEepromPlaintext)
        onDispose { AtlasSecurityGuards.setSecureWindowToken(window, "arduino", false) }
    }

    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium, tonalElevation = 2.dp) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically) {
                Text("Arduino Uno R3 USB-C OTG Probe (v2.0)", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                Text(
                    if (uno.connected) "ONLINE" else if (uno.connecting) "SYNCING…" else "DISCONNECTED",
                    style = MaterialTheme.typography.labelLarge,
                    color = if (uno.connected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Text(uno.status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                OutlinedButton(onClick = { vm.scanArduinoUsb() }) { Text("Scan USB-C OTG") }
                if (uno.connected) {
                    OutlinedButton(onClick = { vm.arduinoRefreshAll() }) { Text("Refresh") }
                    OutlinedButton(onClick = { vm.arduinoAlert(1) }) { Text("Geiger Click") }
                    OutlinedButton(onClick = { vm.arduinoAlert(2) }) { Text("Alarm Chirp") }
                    OutlinedButton(onClick = { vm.disconnectArduino() }) { Text("Disconnect") }
                }
            }

            uno.error?.let { DiagnosticNotice("UNO", it) }

            if (!uno.connected && uno.detectedDevices.isNotEmpty()) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                uno.detectedDevices.forEach { dev ->
                    Text("${dev.recognizedAs} (${dev.vidPid}) — ${dev.productLabel}", style = MaterialTheme.typography.bodySmall)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (!dev.hasPermission) {
                            Button(onClick = { vm.requestArduinoPermission(dev.deviceName) }) { Text("Grant USB Permission") }
                        } else {
                            Button(onClick = { vm.connectArduino(dev.deviceName) }, enabled = !uno.connecting) {
                                Text(if (uno.connecting) "Boot Syncing (1.8s)…" else "Connect Uno R3")
                            }
                        }
                    }
                }
            }

            if (uno.connected) {
                val railStr = uno.vccMv?.let { "${"%.2f".format(it / 1000f)} V" } ?: "—"
                val tempStr = uno.dieTempC?.let { "${"%.1f".format(it)} °C" } ?: "—"
                Text(
                    "ATmega328P · FW v${uno.firmware ?: "2.0"} · USB-C Rail Vcc: $railStr · MCU Die: $tempStr",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.tertiary
                )
                if (uno.trustBadge.isNotBlank()) {
                    Text(
                        "USB-C Hardware Trust: ${uno.trustBadge}",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (uno.trustBadge.startsWith("Verified")) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                    )
                }

                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    listOf(
                        "Scope" to "Scope + FFT",
                        "Logic" to "6-Ch Logic",
                        "Cable" to "Cable/Baud/SPI",
                        "Vault" to "Titan EEPROM",
                        "GPIO" to "GPIO & PWM",
                        "I2C" to "I2C & Serial"
                    ).forEach { (id, label) ->
                        FilterChip(selected = tab == id, onClick = { tab = id }, label = { Text(label) })
                    }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))

                when (tab) {
                    "Scope" -> {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Button(onClick = { vm.arduinoCaptureTurboScope(uno.scopeChannel) }) { Text("Turbo ~55kS/s + FFT (A${uno.scopeChannel})") }
                            OutlinedButton(onClick = { vm.arduinoReadAdc() }) { Text("6-Ch Voltmeter") }
                        }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            (0..5).forEach { ch ->
                                FilterChip(selected = uno.scopeChannel == ch, onClick = { vm.arduinoCaptureTurboScope(ch) }, label = { Text("A$ch") })
                            }
                        }
                        val vcc = (uno.vccMv ?: 5000).coerceAtLeast(1000)
                        uno.adcMillivolts.forEachIndexed { idx, mv ->
                            Text("A$idx: ${"%.3f".format(mv / 1000f)} V ($mv mV)", style = MaterialTheme.typography.labelSmall)
                            LinearProgressIndicator(progress = { (mv.toFloat() / vcc).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                        }
                        uno.turboScope?.let { ts ->
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                            Text(
                                "Turbo Scope A${ts.channel} · ${"%.1f".format(ts.sampleRateHz / 1000f)} kS/s · Vpp ${"%.2f".format(ts.peakToPeakVolts)} V · Peak FFT: ${if (ts.dominantHz > 0f) "${"%.0f".format(ts.dominantHz)} Hz" else "DC / Flat"}",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary
                            )
                            ArduinoOscilloscopeCanvas(ts.samples8Bit, maxVal = 255f)
                            Text("ARMv9 256-pt Electrical Spectrum (0 – ${ts.sampleRateHz / 2000} kHz):", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.tertiary)
                            ElectricalFftBarsCanvas(ts.fftSpectrumNorm)
                        }
                    }

                    "Logic" -> {
                        Text("6-Channel Port-D Direct PIND Logic Analyzer (D2..D7 · 256 frames)", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(0 to "Immediate", 1 to "Rising Edge", 2 to "Falling Edge").forEach { (m, l) ->
                                FilterChip(selected = logicTrigMode == m, onClick = { logicTrigMode = m }, label = { Text(l) })
                            }
                        }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(0 to "Max Speed", 5 to "5 µs/pt", 25 to "25 µs/pt", 100 to "100 µs/pt").forEach { (d, l) ->
                                FilterChip(selected = logicDelayUs == d, onClick = { logicDelayUs = d }, label = { Text(l) })
                            }
                        }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            (2..7).forEach { p ->
                                FilterChip(selected = logicTrigPin == p, onClick = { logicTrigPin = p }, label = { Text("Trig D$p") })
                            }
                        }
                        Button(onClick = { vm.arduinoCaptureLogic(logicTrigMode, logicTrigPin, logicDelayUs) }) { Text("Capture 6-Ch Logic Trace") }
                        uno.logicCapture?.let { lc ->
                            val rateKhz = 1_000_000.0 / lc.dtNs.coerceAtLeast(100L)
                            Text(
                                "Captured ${lc.samples.size} frames @ ${"%.0f".format(rateKhz)} kS/s (${lc.dtNs} ns/pt) · Trigger: ${if (lc.triggered) "FIRED" else "Timeout (Auto)"}",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.tertiary
                            )
                            SixChannelLogicCanvas(lc.samples)
                        }
                    }

                    "Cable" -> {
                        Text("1. 8-Wire Cable Continuity & Short Mapper (D2–D9)", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                        Button(onClick = { vm.arduinoCheckCable() }) { Text("Run 8-Wire Continuity Scan") }
                        uno.cableResult?.let { c ->
                            Text(c.summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                        Text("2. UART Baud-Rate Auto-Detector (Connect TX → D2)", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                        OutlinedButton(onClick = { vm.arduinoDetectBaud() }) { Text("Auto-Detect Baud Rate (D2)") }
                        uno.baudResult?.let { b ->
                            Text(
                                if (b.pulses == 0) "No UART transitions detected on D2 (idle)."
                                else "Estimated Baud: ${b.estimatedBaud} bps (min pulse ${b.minPulseUs} µs across ${b.pulses} edges)",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.tertiary
                            )
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                        Text("3. Hardware SPI JEDEC Flash ID (D10=CS, D11=MOSI, D12=MISO, D13=SCK)", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                        OutlinedButton(onClick = { vm.arduinoProbeSpiId() }) { Text("Probe SPI Flash JEDEC 0x9F") }
                        uno.spiIdResult?.let { s ->
                            Text(s.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
                        }
                    }

                    "Vault" -> {
                        Text("Titan M2 StrongBox ↔ Arduino 1 KB EEPROM Encrypted Dead-Drop", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                        Text(uno.eepromStatus, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        OutlinedTextField(
                            value = eepromInput,
                            onValueChange = { eepromInput = it.take(80) },
                            label = { Text("Secret note to encrypt with Titan M2 & flash to Uno EEPROM (max 80 chars)") },
                            singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                            modifier = Modifier.fillMaxWidth()
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Button(onClick = {
                                val text = eepromInput
                                AtlasBiometricGate.requireUnlock(
                                    context = ctx,
                                    title = "Unlock Titan M2 ↔ Arduino EEPROM",
                                    subtitle = "Encrypt & flash to Uno EEPROM (2h biometric session).",
                                    onUnlocked = {
                                        vaultGateMsg = null
                                        vm.arduinoWriteTitanEeprom(text)
                                        eepromInput = ""
                                    },
                                    onDenied = { vaultGateMsg = "Biometric unlock cancelled: $it" }
                                )
                            }, enabled = eepromInput.isNotBlank()) {
                                Text("Encrypt & Write EEPROM")
                            }
                            OutlinedButton(onClick = {
                                AtlasBiometricGate.requireUnlock(
                                    context = ctx,
                                    title = "Unlock Titan M2 ↔ Arduino EEPROM",
                                    subtitle = "Read & decrypt Uno EEPROM dead-drop (2h session).",
                                    onUnlocked = {
                                        vaultGateMsg = null
                                        vm.arduinoReadTitanEeprom()
                                    },
                                    onDenied = { vaultGateMsg = "Biometric unlock cancelled: $it" }
                                )
                            }) { Text("Read & Decrypt") }
                            OutlinedButton(onClick = {
                                AtlasBiometricGate.requireUnlock(
                                    context = ctx,
                                    title = "Unlock Titan M2 ↔ Arduino EEPROM",
                                    subtitle = "Wipe Uno EEPROM dead-drop (2h session).",
                                    onUnlocked = {
                                        vaultGateMsg = null
                                        vm.arduinoWipeEeprom()
                                    },
                                    onDenied = { vaultGateMsg = "Biometric unlock cancelled: $it" }
                                )
                            }) { Text("Wipe EEPROM") }
                        }
                        vaultGateMsg?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error) }
                        uno.eepromDecryptedText?.let { pt ->
                            Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.small, tonalElevation = 2.dp) {
                                Text("Decrypted by Titan M2: $pt", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(10.dp))
                            }
                        }
                    }

                    "GPIO" -> {
                        Button(onClick = { vm.arduinoReadDigital() }) { Text("Read Logic States (D2–D13)") }
                        if (uno.digitalStates.isNotEmpty()) {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                uno.digitalStates.forEach { (pin, high) ->
                                    FilterChip(selected = selectedPin == pin, onClick = { selectedPin = pin }, label = { Text("D$pin:${if (high) "HI" else "LO"}") })
                                }
                            }
                        }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            OutlinedButton(onClick = { vm.arduinoSetPin(selectedPin, "IN") }) { Text("D$selectedPin IN") }
                            OutlinedButton(onClick = { vm.arduinoSetPin(selectedPin, "PU") }) { Text("PULLUP") }
                            Button(onClick = { vm.arduinoSetPin(selectedPin, "HI") }) { Text("HIGH") }
                            OutlinedButton(onClick = { vm.arduinoSetPin(selectedPin, "LO") }) { Text("LOW") }
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                        Text("Hardware PWM D$pwmPin · Duty ${pwmDuty.toInt()}/255", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(3, 5, 6, 9, 10, 11).forEach { p -> FilterChip(selected = pwmPin == p, onClick = { pwmPin = p }, label = { Text("D$p") }) }
                        }
                        Slider(value = pwmDuty, onValueChange = { pwmDuty = it }, valueRange = 0f..255f)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { vm.arduinoSetPwm(pwmPin, pwmDuty.toInt()) }) { Text("Apply PWM") }
                            OutlinedButton(onClick = { vm.arduinoSetTone(pwmPin, toneHzText.toIntOrNull() ?: 1000) }) { Text("Tone ${toneHzText}Hz") }
                            OutlinedButton(onClick = { vm.arduinoSetTone(pwmPin, 0) }) { Text("Stop") }
                            OutlinedButton(onClick = { vm.arduinoMeasureFreq() }) { Text("Freq (D8)") }
                        }
                        OutlinedTextField(
                            value = toneHzText,
                            onValueChange = { toneHzText = it.filter(Char::isDigit).take(5) },
                            label = { Text("Square-wave Hz (31–65000)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        uno.freqHz?.let { hz ->
                            Text("D8 Counter: ${"%.1f".format(hz)} Hz · Duty ${"%.1f".format(uno.freqDutyPct ?: 0f)}%", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
                        }
                    }

                    "I2C" -> {
                        Text("I2C Scanner (A4=SDA, A5=SCL):", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                        Button(onClick = { vm.arduinoScanI2c() }) { Text("Scan I2C Bus (0x08–0x77)") }
                        if (uno.i2cScanned) {
                            if (uno.i2cDevices.isEmpty()) Text("No I2C devices responded on A4/A5.", style = MaterialTheme.typography.bodySmall)
                            else uno.i2cDevices.forEach { d -> Text("• ${d.addressHex} — ${d.knownChip}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                        OutlinedTextField(
                            value = rawCmd,
                            onValueChange = { rawCmd = it.take(96) },
                            label = { Text("Raw 115200 8N1 Command") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Button(onClick = { vm.arduinoSendRaw(rawCmd) }, enabled = rawCmd.isNotBlank()) { Text("Send Command") }
                        if (uno.terminalLines.isNotEmpty()) {
                            Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.small, tonalElevation = 2.dp) {
                                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    uno.terminalLines.take(10).forEach { line -> Text(line, style = MaterialTheme.typography.labelSmall) }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ArduinoOscilloscopeCanvas(samples: List<Int>, maxVal: Float) {
    val lineColor = MaterialTheme.colorScheme.primary
    val gridColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
    Canvas(Modifier.fillMaxWidth().height(84.dp)) {
        drawLine(gridColor, Offset(0f, size.height * 0.5f), Offset(size.width, size.height * 0.5f), strokeWidth = 1.5f)
        val dx = size.width / (samples.size - 1).coerceAtLeast(1)
        for (i in 0 until samples.size - 1) {
            val y1 = size.height - ((samples[i] / maxVal).coerceIn(0f, 1f) * (size.height - 8f)) - 4f
            val y2 = size.height - ((samples[i + 1] / maxVal).coerceIn(0f, 1f) * (size.height - 8f)) - 4f
            drawLine(lineColor, Offset(i * dx, y1), Offset((i + 1) * dx, y2), strokeWidth = 3f)
        }
    }
}

@Composable
private fun ElectricalFftBarsCanvas(bars: List<Float>) {
    val barColor = MaterialTheme.colorScheme.tertiary
    Canvas(Modifier.fillMaxWidth().height(64.dp)) {
        if (bars.isEmpty()) return@Canvas
        val w = size.width / bars.size
        bars.forEachIndexed { i, v ->
            val h = (v.coerceIn(0f, 1f) * (size.height - 4f)).coerceAtLeast(2f)
            drawRect(barColor, topLeft = Offset(i * w + 1f, size.height - h), size = Size((w - 2f).coerceAtLeast(1f), h))
        }
    }
}

@Composable
private fun SixChannelLogicCanvas(samples: List<Int>) {
    val colors = listOf(
        Color(0xFF4FC3F7), Color(0xFF81C784), Color(0xFFFFB74D),
        Color(0xFFE57373), Color(0xFFBA68C8), Color(0xFF4DB6AC)
    )
    val gridColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f)
    Canvas(Modifier.fillMaxWidth().height(150.dp)) {
        if (samples.size < 2) return@Canvas
        val laneH = size.height / 6f
        val dx = size.width / (samples.size - 1).coerceAtLeast(1)
        for (ch in 0 until 6) {
            val topY = ch * laneH + 5f
            val botY = (ch + 1) * laneH - 5f
            drawLine(gridColor, Offset(0f, botY + 3f), Offset(size.width, botY + 3f), strokeWidth = 1f)
            val color = colors[ch % colors.size]
            for (i in 0 until samples.size - 1) {
                val v1 = ((samples[i] ushr ch) and 1) == 1
                val v2 = ((samples[i + 1] ushr ch) and 1) == 1
                val y1 = if (v1) topY else botY
                val y2 = if (v2) topY else botY
                drawLine(color, Offset(i * dx, y1), Offset((i + 1) * dx, y1), strokeWidth = 2.5f)
                if (v1 != v2) {
                    drawLine(color, Offset((i + 1) * dx, y1), Offset((i + 1) * dx, y2), strokeWidth = 2.5f)
                }
            }
        }
    }
}
