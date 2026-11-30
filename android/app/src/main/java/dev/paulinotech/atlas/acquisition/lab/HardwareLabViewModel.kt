package dev.paulinotech.atlas.acquisition.lab

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.SystemClock
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.paulinotech.atlas.acquisition.bluetooth.BleBeaconState
import dev.paulinotech.atlas.acquisition.bluetooth.BlePeripheralSandbox
import dev.paulinotech.atlas.acquisition.nfc.NfcHceVault
import dev.paulinotech.atlas.tpu.LiteRtAudioBackend
import dev.paulinotech.atlas.tpu.LiteRtVibrationBackend
import dev.paulinotech.atlas.tpu.TpuBackendKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import kotlin.math.PI
import kotlin.math.sin

@Immutable
data class HardwareLabUiState(
    val emf: EmfUiState = EmfUiState(),
    val acoustic: AcousticUiState = AcousticUiState(),
    val gnss: GnssSkyplotState = GnssSkyplotState(),
    val beacon: BleBeaconState = BleBeaconState(),
    val opticalEnv: OpticalEnvUiState = OpticalEnvUiState(),
    val vibration: VibrationUiState = VibrationUiState(),
    val signalGen: SignalGenUiState = SignalGenUiState(),
    val morse: OpticalMorseUiState = OpticalMorseUiState(),
    val wifiAware: WifiAwareUiState = WifiAwareUiState(),
    val ranging: PixelRangingUiState = PixelRangingUiState(),
    val irDetector: IrDetectorUiState = IrDetectorUiState(),
    val thermalPower: ThermalPowerUiState = ThermalPowerUiState(),
    val titan: TitanStrongBoxUiState = TitanStrongBoxUiState(),
    val netToolkit: NetworkToolkitUiState = NetworkToolkitUiState(),
    val compass: CompassUiState = CompassUiState(),
    val tripwire: TripwireUiState = TripwireUiState(),
    val tpuBench: TpuBenchUiState = TpuBenchUiState(),
    val qr: QrToolkitUiState = QrToolkitUiState(),
    val spl: AcousticSplUiState = AcousticSplUiState(),
    val usbAudio: UsbAudioUiState = UsbAudioUiState(),
    val notebook: FieldNotebookUiState = FieldNotebookUiState(),
    val titanSuite: TitanSuiteUiState = TitanSuiteUiState(),
    val blueTeam: BlueTeamUiState = BlueTeamUiState(),
    val netOps: NetOpsUiState = NetOpsUiState(),
    val computeCenter: ComputeCenterUiState = ComputeCenterUiState(),
    val envFusionTpu: dev.paulinotech.atlas.tpu.TpuTriageResult = dev.paulinotech.atlas.tpu.TpuTriageResult(engineTitle = "Sensor-Fusion Brain"),
    val envFusionBusy: Boolean = false,
    val netOpsTpu: dev.paulinotech.atlas.tpu.TpuTriageResult = dev.paulinotech.atlas.tpu.TpuTriageResult(engineTitle = "NetOps/Sec Brain"),
    val netOpsTpuBusy: Boolean = false,
    val arduino: ArduinoUnoUiState = ArduinoUnoUiState(),
    val runtimeDefense: dev.paulinotech.atlas.security.RuntimeDefenseReport = dev.paulinotech.atlas.security.RuntimeDefenseReport(),
    val shredNotice: String? = null,
    val silicon: PixelSiliconReport = PixelSiliconReport()
)

class HardwareLabViewModel(private val appContext: Context) : ViewModel() {
    private val mutable = MutableStateFlow(HardwareLabUiState())
    val state = mutable.asStateFlow()

    private val emfMonitor = EmfSensorMonitor(appContext)
    private val gnssMonitor = GnssSkyplotMonitor(appContext)
    private val beaconSandbox = BlePeripheralSandbox(appContext)
    private val opticalMonitor = PixelOpticalEnvMonitor(appContext)
    private val vibrationAnalyzer = VibrationFftAnalyzer(appContext)
    private val signalGenerator = SignalGenerator()
    private val morseTransmitter = OpticalMorseTransmitter(appContext)
    private val wifiAwareMonitor = WifiAwareNanMonitor(appContext)
    private val rangingMonitor = PixelRangingMonitor(appContext)
    private val irCameraDetector = IrCameraDetector(appContext)
    private val thermalPowerMonitor = ThermalPowerLabMonitor(appContext)
    private val compassMonitor = CompassClinometerMonitor(appContext)
    private val tripwireMonitor = ProximityTripwireMonitor(appContext)
    private val qrToolkit = QrBarcodeToolkit(appContext)
    private val arduinoBridge = ArduinoUnoBridge(appContext)

    private val audioBackend = LiteRtAudioBackend()
    private val audioLock = Mutex()
    private val vibBackend = LiteRtVibrationBackend()
    private val vibLock = Mutex()
    private var vibTpuBusy = false

    private var audioJob: Job? = null
    private var morseJob: Job? = null
    private var benchJob: Job? = null
    private var splJob: Job? = null
    private var secretRevealTimeoutJob: Job? = null
    private val activeNetworkJobsLock = Any()
    private val activeNetworkJobs = mutableListOf<Job>()

    private fun trackNetworkJob(block: suspend () -> Unit): Job {
        val job = viewModelScope.launch(Dispatchers.IO) { block() }
        synchronized(activeNetworkJobsLock) {
            activeNetworkJobs.removeAll { !it.isActive }
            activeNetworkJobs += job
        }
        job.invokeOnCompletion {
            synchronized(activeNetworkJobsLock) { activeNetworkJobs.remove(job) }
        }
        return job
    }

    private fun cancelAllActiveNetworkJobs(reason: String) {
        val snapshot = synchronized(activeNetworkJobsLock) {
            val copy = activeNetworkJobs.toList()
            activeNetworkJobs.clear()
            copy
        }
        snapshot.forEach { it.cancel(CancellationException(reason)) }
        mutable.update { s ->
            s.copy(
                netToolkit = s.netToolkit.copy(
                    pingBusy = false,
                    pingResult = if (s.netToolkit.pingBusy) reason else s.netToolkit.pingResult,
                    dnsBusy = false,
                    dnsResult = if (s.netToolkit.dnsBusy) reason else s.netToolkit.dnsResult,
                    sweepBusy = false,
                    sweepStatus = if (s.netToolkit.sweepBusy) reason else s.netToolkit.sweepStatus
                ),
                computeCenter = s.computeCenter.copy(
                    fastSweep = if (s.computeCenter.fastSweep.running) s.computeCenter.fastSweep.copy(running = false, status = reason, error = reason)
                    else s.computeCenter.fastSweep
                ),
                blueTeam = s.blueTeam.copy(
                    tls = if (s.blueTeam.tls.running) s.blueTeam.tls.copy(running = false, status = reason, error = reason) else s.blueTeam.tls,
                    http = if (s.blueTeam.http.running) s.blueTeam.http.copy(running = false, status = reason, error = reason) else s.blueTeam.http,
                    dns = if (s.blueTeam.dns.running) s.blueTeam.dns.copy(running = false, status = reason, error = reason) else s.blueTeam.dns
                ),
                netOps = s.netOps.copy(
                    splitLatency = if (s.netOps.splitLatency.running) s.netOps.splitLatency.copy(running = false, status = reason, error = reason) else s.netOps.splitLatency,
                    waterfall = if (s.netOps.waterfall.running) s.netOps.waterfall.copy(running = false, error = reason) else s.netOps.waterfall,
                    discovery = if (s.netOps.discovery.running) s.netOps.discovery.copy(running = false, status = reason, error = reason) else s.netOps.discovery,
                    egress = if (s.netOps.egress.running) s.netOps.egress.copy(running = false, status = reason, error = reason) else s.netOps.egress,
                    ntp = if (s.netOps.ntp.running) s.netOps.ntp.copy(running = false, status = reason, error = reason) else s.netOps.ntp,
                    banner = if (s.netOps.banner.running) s.netOps.banner.copy(running = false, status = reason, error = reason) else s.netOps.banner
                )
            )
        }
    }

    private fun armSecretRevealAutoHide(timeoutMs: Long = 30_000L) {
        secretRevealTimeoutJob?.cancel()
        secretRevealTimeoutJob = viewModelScope.launch {
            delay(timeoutMs)
            hideRevealedSecrets()
        }
    }

    init {
        val initQrText = "https://atlas.local/pixel"
        val loadedSnaps = FieldSnapshotNotebook.load(appContext)
        mutable.update {
            it.copy(
                emf = it.emf.copy(available = emfMonitor.isAvailable),
                wifiAware = wifiAwareMonitor.inspectHardware(),
                thermalPower = thermalPowerMonitor.inspectStatic(),
                titan = TitanStrongBoxTools.initialState(appContext),
                netToolkit = NetworkDiagnosticsToolkit.inspectActiveNetwork(appContext),
                qr = QrToolkitUiState(genInput = initQrText, genMatrix = QrBarcodeToolkit.generateQr(initQrText)),
                usbAudio = UsbAudioInspector.inspect(appContext),
                notebook = FieldNotebookUiState(
                    snapshots = loadedSnaps,
                    status = if (loadedSnaps.isEmpty()) "Tap 'Capture Field Snapshot' to log all live Pixel sensors, thermal/power & RF state."
                    else "${loadedSnaps.size} saved field snapshot(s) in local notebook"
                ),
                titanSuite = TitanM2HardwareEngine.loadInitialState(appContext),
                blueTeam = BlueTeamUiState(posture = BlueTeamOfflineAuditor.auditDevicePosture(appContext)),
                netOps = NetOpsUiState(
                    wol = WolReport(
                        savedHosts = NetOpsNetworkEngine.loadWolHosts(appContext),
                        broadcastAddress = NetOpsNetworkEngine.detectBroadcastAddress(appContext)
                    )
                ),
                computeCenter = ComputeCenterUiState(
                    cpuBench = CpuComputeResult(cores = HeterogeneousComputeEngine.readCpuTopology())
                ),
                arduino = ArduinoUnoUiState(detectedDevices = arduinoBridge.scanDevices()),
                runtimeDefense = dev.paulinotech.atlas.security.AtlasRuntimeDefense.inspect(appContext),
                silicon = PixelSiliconProbe.inspect(appContext)
            )
        }
    }

    // --- 1. EMF / Magnetometer ---
    fun startEmf() {
        val ok = emfMonitor.start { next -> mutable.update { it.copy(emf = next) } }
        if (!ok) mutable.update { it.copy(emf = it.emf.copy(running = false, available = false, classification = "Magnetometer unavailable")) }
    }

    fun zeroEmf() {
        emfMonitor.zeroBaseline(mutable.value.emf.magnitudeUt)
        mutable.update { it.copy(emf = it.emf.copy(baselineUt = it.emf.magnitudeUt, deltaUt = 0f, peakUt = 0f)) }
    }

    fun stopEmf() {
        emfMonitor.stop()
        mutable.update { it.copy(emf = it.emf.copy(running = false, classification = "Idle")) }
    }

    // --- 2. 18-22 kHz Ultrasonic / Acoustic Tensor G5 TPU Analyzer ---
    @SuppressLint("MissingPermission")
    fun startAcoustic() {
        if (audioJob?.isActive == true) return
        // Exclusive MEMS Microphone arbitration: cleanly release SPL meter before claiming AudioRecord
        stopSplMeter()
        audioJob = viewModelScope.launch(Dispatchers.IO) {
            var recorder: AudioRecord? = null
            try {
                val loaded = audioLock.withLock { openAudioTpuLocked() }
                val minBuf = AudioRecord.getMinBufferSize(
                    AcousticSpectrumMath.SAMPLE_RATE_HZ,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT
                ).coerceAtLeast(AcousticSpectrumMath.FFT_SIZE * 2)

                recorder = AudioRecord(
                    MediaRecorder.AudioSource.UNPROCESSED,
                    AcousticSpectrumMath.SAMPLE_RATE_HZ,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    minBuf * 2
                )
                if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                    recorder.release()
                    recorder = AudioRecord(
                        MediaRecorder.AudioSource.MIC,
                        AcousticSpectrumMath.SAMPLE_RATE_HZ,
                        AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT,
                        minBuf * 2
                    )
                }
                check(recorder.state == AudioRecord.STATE_INITIALIZED) { "AudioRecord failed to initialize at 48 kHz." }
                recorder.startRecording()
                val pcm = ShortArray(AcousticSpectrumMath.FFT_SIZE)
                val out8 = FloatArray(LiteRtAudioBackend.OUTPUT_FLOATS)
                val startedAt = SystemClock.elapsedRealtime()

                while (isActive && SystemClock.elapsedRealtime() - startedAt < 60_000L) {
                    val read = recorder.read(pcm, 0, pcm.size)
                    if (read <= 0) { delay(25); continue }
                    val feat = AcousticSpectrumMath.extract64Bins(pcm)
                    val next = if (loaded) {
                        val t0 = SystemClock.elapsedRealtimeNanos()
                        val ok = audioLock.withLock { audioBackend.run(feat.bins64, out8) }
                        val ms = (SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000f
                        if (ok) AcousticSpectrumMath.decodeOutput(out8, feat, ms, audioBackend.kind)
                        else AcousticSpectrumMath.fallbackClassify(feat)
                    } else AcousticSpectrumMath.fallbackClassify(feat)
                    mutable.update { it.copy(acoustic = next) }
                    delay(65)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (sec: SecurityException) {
                mutable.update { it.copy(acoustic = it.acoustic.copy(running = false, error = "Grant Microphone permission to analyze live 0–24 kHz audio.")) }
            } catch (err: Exception) {
                mutable.update { it.copy(acoustic = it.acoustic.copy(running = false, error = err.message ?: err.javaClass.simpleName)) }
            } finally {
                try { recorder?.stop() } catch (_: Exception) {}
                try { recorder?.release() } catch (_: Exception) {}
                audioLock.withLock { audioBackend.close() }
                mutable.update { cur ->
                    cur.copy(
                        acoustic = cur.acoustic.copy(
                            running = false,
                            backend = TpuBackendKind.UNLOADED,
                            status = "Acoustic analyzer stopped — TPU unloaded (model released)"
                        )
                    )
                }
            }
        }
    }

    fun runAcousticTpuSelfTest() {
        if (audioJob?.isActive == true) return
        viewModelScope.launch(Dispatchers.Default) {
            audioLock.withLock {
                val loaded = openAudioTpuLocked()
                val pcm = ShortArray(AcousticSpectrumMath.FFT_SIZE) { i ->
                    val phase = 2.0 * PI * 19_500.0 * i / AcousticSpectrumMath.SAMPLE_RATE_HZ
                    (sin(phase) * 20_000.0).toInt().toShort()
                }
                val feat = AcousticSpectrumMath.extract64Bins(pcm)
                val out8 = FloatArray(LiteRtAudioBackend.OUTPUT_FLOATS)
                val result = if (loaded) {
                    repeat(3) { audioBackend.run(feat.bins64, out8) }
                    val t0 = SystemClock.elapsedRealtimeNanos()
                    val ok = audioBackend.run(feat.bins64, out8)
                    val ms = (SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000f
                    if (ok) AcousticSpectrumMath.decodeOutput(out8, feat, ms, audioBackend.kind)
                    else AcousticSpectrumMath.fallbackClassify(feat)
                } else AcousticSpectrumMath.fallbackClassify(feat)
                audioBackend.close()
                mutable.update {
                    it.copy(
                        acoustic = result.copy(
                            running = false,
                            backend = TpuBackendKind.UNLOADED,
                            status = "Self-test (19.5 kHz) on ${result.backend.label}: ${result.topClass} (${(result.topConfidence * 100).toInt()}%) in ${"%.2f".format(result.latencyMs ?: 0f)} ms — TPU unloaded (model released)"
                        )
                    )
                }
            }
        }
    }

    fun stopAcoustic() {
        audioJob?.cancel()
        audioJob = null
    }

    // --- 3. BLE Peripheral / Beacon Sandbox ---
    fun startBeacon(label: String, major: Int, minor: Int) {
        beaconSandbox.start(label, major, minor) { next -> mutable.update { it.copy(beacon = next) } }
    }

    fun stopBeacon() {
        beaconSandbox.stop()
        mutable.update { it.copy(beacon = it.beacon.copy(active = false, status = "Beacon sandbox stopped", error = null)) }
    }

    // --- 4. GNSS Dual-Frequency L1/L5 Satellite Skyplot ---
    fun startGnss() {
        gnssMonitor.start { next ->
            if (next.fixLat != null && next.fixLon != null) {
                compassMonitor.setDeclinationFromLocation(next.fixLat, next.fixLon, next.fixAltMeters ?: 0.0)
            }
            mutable.update { it.copy(gnss = next) }
        }
    }

    fun stopGnss() {
        gnssMonitor.stop()
        mutable.update { it.copy(gnss = it.gnss.copy(running = false, status = "GNSS skyplot stopped")) }
    }

    // --- 5. Pixel Optical / Spectral / Barometric / Die Temp Lab ---
    fun startOpticalEnv() {
        opticalMonitor.start { next -> mutable.update { it.copy(opticalEnv = next) } }
    }

    fun zeroElevation() {
        opticalMonitor.zeroElevation()
        mutable.update { it.copy(opticalEnv = it.opticalEnv.copy(baselineAltitudeMeters = it.opticalEnv.altitudeMeters, relativeFloorMeters = 0f)) }
    }

    fun stopOpticalEnv() {
        opticalMonitor.stop()
        mutable.update { it.copy(opticalEnv = it.opticalEnv.copy(running = false, lightFlickerHint = "Idle")) }
    }

    // --- 6. 400 Hz Seismometer, Vibration FFT & 3rd Tensor G5 TPU Mechanical Classifier ---
    fun startVibration() {
        viewModelScope.launch(Dispatchers.Default) {
            vibLock.withLock { openVibrationTpuLocked() }
        }
        vibrationAnalyzer.start { bundle ->
            mutable.update { cur ->
                cur.copy(
                    vibration = bundle.ui.copy(
                        tpuClass = cur.vibration.tpuClass,
                        tpuConfidence = cur.vibration.tpuConfidence,
                        anomalyScore = cur.vibration.anomalyScore,
                        rotationalScore = cur.vibration.rotationalScore,
                        tpuLatencyMs = cur.vibration.tpuLatencyMs,
                        tpuBackend = vibBackend.kind,
                        tpuStatus = cur.vibration.tpuStatus
                    )
                )
            }
            if (!vibTpuBusy) {
                vibTpuBusy = true
                viewModelScope.launch(Dispatchers.Default) {
                    try {
                        val out8 = FloatArray(LiteRtVibrationBackend.OUTPUT_FLOATS)
                        val classified = vibLock.withLock {
                            if (vibBackend.kind == TpuBackendKind.UNLOADED) openVibrationTpuLocked()
                            if (vibBackend.kind != TpuBackendKind.UNLOADED) {
                                val t0 = SystemClock.elapsedRealtimeNanos()
                                val ok = vibBackend.run(bundle.features64, out8)
                                val ms = (SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000f
                                if (ok) VibrationFftAnalyzer.decodeTpuOutput(out8, bundle.ui, ms, vibBackend.kind) else null
                            } else null
                        }
                        if (classified != null) {
                            mutable.update { cur ->
                                if (cur.vibration.running) cur.copy(vibration = classified) else cur
                            }
                        }
                    } finally {
                        vibTpuBusy = false
                    }
                }
            }
        }
    }

    fun runVibrationTpuSelfTest() {
        if (mutable.value.vibration.running) return
        viewModelScope.launch(Dispatchers.Default) {
            vibLock.withLock {
                val loaded = openVibrationTpuLocked()
                val fs = 256f
                val samples = FloatArray(VibrationFftAnalyzer.FFT_N) { i ->
                    (0.75 * sin(2.0 * PI * 60.0 * i / fs) + 0.25 * sin(2.0 * PI * 120.0 * i / fs)).toFloat()
                }
                val bundle = VibrationFftAnalyzer.analyzeFrameWithFeatures(samples, fs, 0.12f, 0f, 0f)
                val out8 = FloatArray(LiteRtVibrationBackend.OUTPUT_FLOATS)
                val res = if (loaded) {
                    repeat(3) { vibBackend.run(bundle.features64, out8) }
                    val t0 = SystemClock.elapsedRealtimeNanos()
                    val ok = vibBackend.run(bundle.features64, out8)
                    val ms = (SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000f
                    if (ok) VibrationFftAnalyzer.decodeTpuOutput(out8, bundle.ui, ms, vibBackend.kind) else bundle.ui
                } else bundle.ui
                vibBackend.close()
                mutable.update {
                    it.copy(
                        vibration = res.copy(
                            running = false,
                            tpuBackend = TpuBackendKind.UNLOADED,
                            tpuStatus = "Self-test (60 Hz motor) on ${res.tpuBackend.label}: ${res.tpuClass} (${(res.tpuConfidence * 100).toInt()}%) in ${"%.2f".format(res.tpuLatencyMs ?: 0f)} ms — TPU unloaded (model released)"
                        )
                    )
                }
            }
        }
    }

    fun resetVibrationPeak() {
        vibrationAnalyzer.resetPeak()
        mutable.update { it.copy(vibration = it.vibration.copy(peakG = 0f)) }
    }

    fun stopVibration() {
        vibrationAnalyzer.stop()
        viewModelScope.launch(Dispatchers.Default) {
            vibLock.withLock { vibBackend.close() }
        }
        mutable.update {
            it.copy(
                vibration = it.vibration.copy(
                    running = false,
                    assessment = "Idle",
                    tpuBackend = TpuBackendKind.UNLOADED,
                    tpuStatus = "Vibration stopped — TPU unloaded (model released)"
                )
            )
        }
    }

    // --- 7. Pocket Audio / Ultrasonic / DTMF Function Generator ---
    fun startTone(freqHz: Int, shape: WaveShape) {
        val clamped = freqHz.coerceIn(20, 21_000)
        signalGenerator.startTone(clamped, shape)
        mutable.update {
            it.copy(signalGen = SignalGenUiState(true, clamped, shape, "Generating ${shape.label} @ $clamped Hz (48 kHz PCM)"))
        }
    }

    fun playDtmf(digit: Char) {
        signalGenerator.playDtmfBurst(digit)
        val pair = SignalGenerator.DTMF_TABLE[digit]
        mutable.update {
            it.copy(signalGen = it.signalGen.copy(playing = false, status = "DTMF '$digit' (${pair?.first} + ${pair?.second} Hz)"))
        }
    }

    fun stopTone() {
        signalGenerator.stop()
        mutable.update { it.copy(signalGen = it.signalGen.copy(playing = false, status = "Signal generator stopped")) }
    }

    // --- 8. Optical Flash Morse Transmitter ---
    fun startMorse(text: String, wpm: Int = 12) {
        if (morseJob?.isActive == true) return
        // Exclusive Camera2 / Torch arbitration: release rear camera pipelines before driving torch LED
        if (mutable.value.qr.scanning) stopQrScan()
        if (mutable.value.irDetector.running) stopIrDetector()
        morseJob = viewModelScope.launch(Dispatchers.Default) {
            morseTransmitter.transmit(text, wpm) { next -> mutable.update { it.copy(morse = next) } }
        }
    }

    fun stopMorse() {
        morseJob?.cancel()
        morseJob = null
        morseTransmitter.forceOff()
        mutable.update { it.copy(morse = it.morse.copy(transmitting = false, torchOn = false, status = "Optical flash transmitter stopped")) }
    }

    // --- 9. Wi-Fi Aware (NAN) Peer Discovery & Messaging ---
    fun startWifiAware(beaconTag: String = "Atlas-Pixel") {
        wifiAwareMonitor.start(beaconTag) { next -> mutable.update { it.copy(wifiAware = next) } }
    }

    fun sendWifiAwarePing(text: String) {
        wifiAwareMonitor.sendPingToPeers(text) { next -> mutable.update { it.copy(wifiAware = next) } }
    }

    fun stopWifiAware() {
        wifiAwareMonitor.stop()
        val hw = wifiAwareMonitor.inspectHardware()
        mutable.update { it.copy(wifiAware = hw.copy(active = false, publishing = false, subscribing = false, status = "Wi-Fi Aware NAN stopped")) }
    }

    // --- 10. Android 17 Unified Ranging ---
    fun probeRanging() {
        rangingMonitor.probe { next -> mutable.update { it.copy(ranging = next) } }
    }

    fun stopRanging() {
        rangingMonitor.stop()
        mutable.update { it.copy(ranging = it.ranging.copy(probing = false, status = "Ranging capabilities listener stopped")) }
    }

    // --- 11. Camera Near-IR (940 nm) Detector ---
    fun startIrDetector(useFrontCamera: Boolean = true) {
        // Exclusive Camera2 arbitration: release QR scanner & rear torch before opening Camera2
        if (mutable.value.qr.scanning) stopQrScan()
        if (!useFrontCamera && mutable.value.morse.transmitting) stopMorse()
        irCameraDetector.start(useFrontCamera) { next -> mutable.update { it.copy(irDetector = next) } }
    }

    fun stopIrDetector() {
        irCameraDetector.stop()
        mutable.update {
            it.copy(irDetector = it.irDetector.copy(running = false, detectedLabel = "Idle", status = "Near-IR camera detector stopped"))
        }
    }

    // --- 12. Thermal, Multi-Die Thermometer & Live Wattmeter Lab ---
    fun startThermalPower() {
        thermalPowerMonitor.start { next ->
            mutable.update { cur -> cur.copy(thermalPower = next.copy(useFahrenheit = cur.thermalPower.useFahrenheit)) }
        }
    }

    fun toggleThermalUnit() {
        mutable.update { it.copy(thermalPower = it.thermalPower.copy(useFahrenheit = !it.thermalPower.useFahrenheit)) }
    }

    fun launchPixelThermometer(): Boolean = thermalPowerMonitor.launchPixelThermometer()

    fun stopThermalPower() {
        thermalPowerMonitor.stop()
        mutable.update { it.copy(thermalPower = it.thermalPower.copy(running = false, status = "Thermal & Wattmeter Lab stopped")) }
    }

    // --- 13. Titan M2 StrongBox HSM & Crypto Vault ---
    fun runTitanM2Test() {
        if (mutable.value.titan.busy) return
        mutable.update { it.copy(titan = it.titan.copy(busy = true, error = null, attestationSummary = "Running EC P-256 KeyGen & ECDSA Sign inside Titan M2 StrongBox…")) }
        viewModelScope.launch(Dispatchers.Default) {
            val res = TitanStrongBoxTools.runTitanM2SelfTest(appContext)
            mutable.update { cur ->
                cur.copy(titan = res.copy(
                    generatedSecret = cur.titan.generatedSecret,
                    hashInput = cur.titan.hashInput,
                    sha256Hex = cur.titan.sha256Hex,
                    sha512Hex = cur.titan.sha512Hex,
                    base64Encoded = cur.titan.base64Encoded
                ))
            }
        }
    }

    fun generateSecret(mode: String) {
        val secret = TitanStrongBoxTools.generateSecret(mode)
        mutable.update { it.copy(titan = it.titan.copy(generatedSecret = secret)) }
    }

    fun updateHashInput(text: String) {
        val (s256, s512, b64) = TitanStrongBoxTools.computeDigests(text)
        mutable.update { it.copy(titan = it.titan.copy(hashInput = text, sha256Hex = s256, sha512Hex = s512, base64Encoded = b64)) }
    }

    // --- 14. Wi-Fi 7 MLO / PHY Link + Ping / DNS / LAN Sweeper ---
    fun refreshNetworkToolkit() {
        val info = NetworkDiagnosticsToolkit.inspectActiveNetwork(appContext)
        mutable.update { cur ->
            cur.copy(netToolkit = info.copy(
                pingResult = cur.netToolkit.pingResult,
                dnsResult = cur.netToolkit.dnsResult,
                sweepStatus = cur.netToolkit.sweepStatus,
                sweepHosts = cur.netToolkit.sweepHosts
            ))
        }
    }

    fun runPing(host: String) {
        if (mutable.value.netToolkit.pingBusy) return
        mutable.update { it.copy(netToolkit = it.netToolkit.copy(pingBusy = true, pingResult = "Pinging $host…")) }
        trackNetworkJob {
            val res = NetworkDiagnosticsToolkit.runPing(host)
            mutable.update { it.copy(netToolkit = it.netToolkit.copy(pingBusy = false, pingResult = res)) }
        }
    }

    fun runDnsLookup(host: String) {
        if (mutable.value.netToolkit.dnsBusy) return
        mutable.update { it.copy(netToolkit = it.netToolkit.copy(dnsBusy = true, dnsResult = "Resolving $host…")) }
        trackNetworkJob {
            val res = NetworkDiagnosticsToolkit.resolveDns(host)
            mutable.update { it.copy(netToolkit = it.netToolkit.copy(dnsBusy = false, dnsResult = res)) }
        }
    }

    fun runLanSweep() {
        if (mutable.value.netToolkit.sweepBusy) return
        val ip = NetworkDiagnosticsToolkit.inspectActiveNetwork(appContext).localIpv4
        mutable.update { it.copy(netToolkit = it.netToolkit.copy(sweepBusy = true, sweepStatus = "Sweeping local /24 subnet…", sweepHosts = emptyList())) }
        trackNetworkJob {
            val (status, hosts) = NetworkDiagnosticsToolkit.sweepLocalSubnet(ip)
            mutable.update { it.copy(netToolkit = it.netToolkit.copy(sweepBusy = false, sweepStatus = status, sweepHosts = hosts)) }
        }
    }

    // --- 15. Precision 360° Compass & Clinometer ---
    fun startCompass() {
        compassMonitor.start { next -> mutable.update { it.copy(compass = next) } }
    }

    fun toggleCompassLock() {
        val cur = mutable.value.compass
        val target = if (cur.lockedTargetDeg == null) (cur.trueHeadingDeg ?: cur.magneticHeadingDeg) else null
        compassMonitor.lockTarget(target)
        mutable.update { it.copy(compass = it.compass.copy(lockedTargetDeg = target, turnDeltaDeg = if (target == null) null else 0f)) }
    }

    fun stopCompass() {
        compassMonitor.stop()
        mutable.update { it.copy(compass = it.compass.copy(running = false)) }
    }

    // --- 16. Proximity / Motion Tripwire & Kelvin CCT ---
    fun startTripwire() {
        tripwireMonitor.start { next -> mutable.update { it.copy(tripwire = next) } }
    }

    fun resetTripwire() {
        tripwireMonitor.resetCount { next -> mutable.update { it.copy(tripwire = next) } }
    }

    fun stopTripwire() {
        tripwireMonitor.stop()
        mutable.update { it.copy(tripwire = it.tripwire.copy(armed = false)) }
    }

    // --- 17. Triple-Engine Tensor G5 TPU Live Benchmark ---
    fun runTpuTripleBenchmark() {
        if (benchJob?.isActive == true) return
        // Exclusive Tensor G5 NPU arbitration: stop live TPU streams so p50/p95 numbers are uncontended
        stopAcoustic()
        stopVibration()
        mutable.update { it.copy(tpuBench = TpuBenchUiState(running = true, status = "Benchmarking RF Brain + Ultrasonic + Vibration on Tensor G5 TPU…")) }
        benchJob = viewModelScope.launch {
            val res = TpuBenchmarkSuite.runAllThreeEngines(appContext, iterations = 50)
            mutable.update { it.copy(tpuBench = res) }
        }
    }

    // --- 18. QR / Barcode Scanner, Generator & NFC HCE Vault Bridge ---
    fun startQrScan() {
        // Exclusive Camera2 arbitration: release IR detector & rear flash Morse before opening rear camera
        if (mutable.value.irDetector.running) stopIrDetector()
        if (mutable.value.morse.transmitting) stopMorse()
        qrToolkit.startScan(
            onScan = { parsed ->
                mutable.update { cur ->
                    // Never keep credential-bearing scans in scanHistory; keep lastScan masked by default
                    val hist = if (parsed.containsSecret) cur.qr.scanHistory
                    else (listOf(parsed) + cur.qr.scanHistory.filterNot { it.rawText == parsed.rawText }).take(16)
                    cur.copy(
                        qr = cur.qr.copy(
                            lastScan = parsed,
                            revealSecret = false,
                            scanHistory = hist,
                            status = "Scanned ${parsed.kind} (${parsed.format}): ${parsed.title}",
                            nfcBridgeNotice = null,
                            error = null
                        )
                    )
                }
            },
            onStatus = { active, st, err ->
                mutable.update { cur -> cur.copy(qr = cur.qr.copy(scanning = active, status = st, error = err)) }
            }
        )
    }

    fun setQrSecretRevealed(revealed: Boolean) {
        if (revealed) {
            val block = dev.paulinotech.atlas.security.AtlasRuntimeDefense.secretDisclosureBlockReason(mutable.value.runtimeDefense.externalDisplays)
            if (block != null) {
                mutable.update { it.copy(qr = it.qr.copy(revealSecret = false, error = block)) }
                return
            }
            armSecretRevealAutoHide()
        }
        mutable.update { it.copy(qr = it.qr.copy(revealSecret = revealed, error = null)) }
    }

    fun clearSensitiveQrScans() {
        mutable.update { cur ->
            val lastIsSecret = cur.qr.lastScan?.containsSecret == true
            val genIsSecret = QrBarcodeToolkit.parsePayload(cur.qr.genInput).containsSecret
            cur.copy(
                qr = cur.qr.copy(
                    lastScan = if (lastIsSecret) null else cur.qr.lastScan,
                    revealSecret = false,
                    scanHistory = cur.qr.scanHistory.filterNot { it.containsSecret },
                    genInput = if (genIsSecret) "https://atlas.local/pixel" else cur.qr.genInput,
                    genMatrix = if (genIsSecret) QrBarcodeToolkit.generateQr("https://atlas.local/pixel") else cur.qr.genMatrix,
                    status = if (lastIsSecret) "Sensitive QR scan cleared from memory." else cur.qr.status
                )
            )
        }
    }

    fun stopQrScan() {
        qrToolkit.stopScan()
        mutable.update { it.copy(qr = it.qr.copy(scanning = false, status = "QR / Barcode scanner stopped")) }
    }

    fun updateQrGenerator(text: String) {
        val mat = QrBarcodeToolkit.generateQr(text)
        mutable.update { it.copy(qr = it.qr.copy(genInput = text, genMatrix = mat, nfcBridgeNotice = null)) }
    }

    fun cloneToNfcHceVault(label: String, payload: String) {
        val trimmed = payload.trim()
        if (trimmed.isEmpty()) return
        val isUri = trimmed.startsWith("http://", true) || trimmed.startsWith("https://", true) ||
            trimmed.startsWith("mailto:", true) || trimmed.startsWith("tel:", true)
        val tok = NfcHceVault.addToken(label.ifBlank { "QR Token" }, isUri, trimmed)
        val notice = if (tok != null) {
            "Saved '${tok.label}' to NFC HCE Vault! Open NFC tab -> Enable HCE to tap-emulate."
        } else {
            NfcHceVault.state.value.error ?: "Failed to save token to encrypted NFC HCE Vault (prior tokens preserved)."
        }
        mutable.update { it.copy(qr = it.qr.copy(nfcBridgeNotice = notice)) }
    }

    // --- 19. Acoustic SPL Decibel Meter & Room RT60 Echo Sonar ---
    fun startSplMeter() {
        if (splJob?.isActive == true) return
        stopAcoustic()
        splJob = viewModelScope.launch {
            AcousticSplMeter.runLiveMeter { next -> mutable.update { it.copy(spl = next) } }
        }
    }

    fun stopSplMeter() {
        splJob?.cancel()
        splJob = null
        mutable.update { it.copy(spl = it.spl.copy(running = false, noiseLabel = "Idle")) }
    }

    // --- 20. USB-C Peripheral, Audio Route & MIDI Inspector ---
    fun refreshUsbAudio() {
        mutable.update { it.copy(usbAudio = UsbAudioInspector.inspect(appContext)) }
    }

    // --- 21. Field Snapshot Notebook ---
    fun captureFieldSnapshot(note: String) {
        val snap = FieldSnapshotNotebook.createSnapshot(mutable.value, note)
        val updated = (listOf(snap) + mutable.value.notebook.snapshots).take(50)
        FieldSnapshotNotebook.saveAll(appContext, updated)
        mutable.update {
            it.copy(notebook = FieldNotebookUiState(updated, "Captured '${snap.note}' (${updated.size} total in notebook)"))
        }
    }

    fun clearFieldNotebook() {
        FieldSnapshotNotebook.saveAll(appContext, emptyList())
        mutable.update { it.copy(notebook = FieldNotebookUiState(emptyList(), "Field notebook cleared")) }
    }

    // --- 22. Complete Titan M2 StrongBox Hardware Security Suite ---
    fun runTitanAttestationInspector() {
        if (mutable.value.titanSuite.busy) return
        mutable.update { it.copy(titanSuite = it.titanSuite.copy(busy = true, error = null)) }
        viewModelScope.launch(Dispatchers.Default) {
            try {
                val (parsed, summary, count) = TitanM2HardwareEngine.runFullAttestation(appContext)
                mutable.update {
                    it.copy(titanSuite = it.titanSuite.copy(busy = false, attestation = parsed, attestationSummary = summary, certChainCount = count, error = null))
                }
            } catch (e: Exception) {
                mutable.update { it.copy(titanSuite = it.titanSuite.copy(busy = false, error = "Attestation error: ${e.message}")) }
            }
        }
    }

    fun pinCurrentAttestationBaseline() {
        val current = mutable.value.titanSuite.attestation ?: return
        viewModelScope.launch(Dispatchers.Default) {
            TitanM2HardwareEngine.pinAttestationBaseline(appContext, current)
            runTitanAttestationInspector()
            refreshRuntimeDefense()
        }
    }

    fun clearAttestationBaseline() {
        viewModelScope.launch(Dispatchers.Default) {
            TitanM2HardwareEngine.clearAttestationBaseline(appContext)
            runTitanAttestationInspector()
            refreshRuntimeDefense()
        }
    }

    fun setHardwareBioBind(enabled: Boolean) {
        mutable.update { it.copy(titanSuite = it.titanSuite.copy(hardwareBioBindEnabled = enabled)) }
    }

    fun saveTitanVaultSecret(label: String, plaintext: String) {
        if (plaintext.isBlank()) return
        val bioBind = mutable.value.titanSuite.hardwareBioBindEnabled
        mutable.update { it.copy(titanSuite = it.titanSuite.copy(busy = true, error = null)) }
        viewModelScope.launch(Dispatchers.Default) {
            try {
                val (entries, level) = TitanM2HardwareEngine.encryptAndSaveVaultSecret(appContext, label, plaintext, hardwareBioBind = bioBind)
                mutable.update {
                    it.copy(titanSuite = it.titanSuite.copy(busy = false, vaultEntries = entries, vaultKeyLevel = level, revealedVaultId = null, revealedPlaintext = null, error = null))
                }
                refreshRuntimeDefense()
            } catch (e: Exception) {
                mutable.update { it.copy(titanSuite = it.titanSuite.copy(busy = false, error = "Vault encrypt error: ${e.message}")) }
            }
        }
    }

    fun hideRevealedSecrets() {
        secretRevealTimeoutJob?.cancel()
        secretRevealTimeoutJob = null
        clearSensitiveQrScans()
        mutable.update {
            it.copy(
                titanSuite = it.titanSuite.copy(revealedVaultId = null, revealedPlaintext = null),
                arduino = it.arduino.copy(eepromDecryptedText = null)
            )
        }
    }

    fun revealTitanVaultSecret(entry: VaultEntryMeta) {
        if (mutable.value.titanSuite.revealedVaultId == entry.id) {
            mutable.update { it.copy(titanSuite = it.titanSuite.copy(revealedVaultId = null, revealedPlaintext = null)) }
            return
        }
        val block = dev.paulinotech.atlas.security.AtlasRuntimeDefense.secretDisclosureBlockReason(mutable.value.runtimeDefense.externalDisplays)
        if (block != null) {
            mutable.update { it.copy(titanSuite = it.titanSuite.copy(revealedVaultId = null, revealedPlaintext = null, error = block)) }
            return
        }
        viewModelScope.launch(Dispatchers.Default) {
            try {
                val plain = TitanM2HardwareEngine.decryptVaultSecret(appContext, entry)
                mutable.update { it.copy(titanSuite = it.titanSuite.copy(revealedVaultId = entry.id, revealedPlaintext = plain, error = null)) }
                armSecretRevealAutoHide()
            } catch (e: SecurityException) {
                dev.paulinotech.atlas.security.AtlasBiometricGate.lockNow()
                mutable.update { it.copy(titanSuite = it.titanSuite.copy(revealedVaultId = null, revealedPlaintext = null, error = e.message ?: "Titan M2 KeyMint requires fresh biometric unlock.")) }
            } catch (e: Exception) {
                mutable.update { it.copy(titanSuite = it.titanSuite.copy(error = "Vault decrypt error: ${e.message}")) }
            }
        }
    }

    fun refreshRuntimeDefense() {
        viewModelScope.launch(Dispatchers.IO) {
            val report = dev.paulinotech.atlas.security.AtlasRuntimeDefense.inspect(appContext)
            if (report.externalDisplays.isNotEmpty()) {
                hideRevealedSecrets()
            }
            mutable.update { it.copy(runtimeDefense = report) }
        }
    }

    fun retryLegacyTelemetryMigration() {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                dev.paulinotech.atlas.telemetry.TelemetryRepository.get(appContext).retryLegacyMigration()
            } catch (_: Exception) { }
            refreshRuntimeDefense()
        }
    }

    fun setAirGapMode(enabled: Boolean) {
        dev.paulinotech.atlas.security.AtlasSecurityGuards.setAirGapMode(enabled)
        if (enabled) {
            // Immediately cancel ALL active network/probe jobs AND stop active Atlas RF transmitters
            cancelAllActiveNetworkJobs("Stopped immediately by App TX/Net Lock")
            stopBeacon()
            stopWifiAware()
            NfcHceVault.setEnabled(false)
        }
        refreshRuntimeDefense()
    }

    fun executeEmergencyShred() {
        viewModelScope.launch(Dispatchers.IO) {
            dev.paulinotech.atlas.security.AtlasBiometricGate.lockNow()
            dev.paulinotech.atlas.security.AtlasSecurityGuards.clearClipboardNow(appContext)
            NfcHceVault.setEnabled(false)
            disconnectArduino()
            val rowsWiped = try {
                dev.paulinotech.atlas.telemetry.TelemetryRepository.get(appContext).shredAll()
            } catch (_: Exception) { 0 }
            val keysWiped = TitanM2HardwareEngine.emergencyShredAllHardwareKeysAndFiles(appContext)
            dev.paulinotech.atlas.security.AtlasSecurityAuditLog.resetForEmergencyShred()
            dev.paulinotech.atlas.security.AtlasSecurityAuditLog.record("EMERGENCY_SHRED", "Wiped $rowsWiped DB rows, $keysWiped Titan keys & all local files")
            val freshDefense = dev.paulinotech.atlas.security.AtlasRuntimeDefense.inspect(appContext)
            mutable.update {
                it.copy(
                    titanSuite = TitanM2HardwareEngine.loadInitialState(appContext),
                    notebook = FieldNotebookUiState(status = "Emergency shred complete — notebook wiped."),
                    netOps = it.netOps.copy(wol = WolReport(lastStatus = "Emergency shred complete — saved WoL hosts wiped.")),
                    runtimeDefense = freshDefense,
                    shredNotice = "Shred complete: $rowsWiped telemetry row(s) + $keysWiped Titan M2 key(s) + all local encrypted files overwritten and removed."
                )
            }
        }
    }

    fun deleteTitanVaultSecret(id: String) {
        viewModelScope.launch(Dispatchers.Default) {
            try {
                val next = TitanM2HardwareEngine.deleteVaultSecret(appContext, id)
                mutable.update {
                    it.copy(titanSuite = it.titanSuite.copy(
                        vaultEntries = next,
                        revealedVaultId = if (it.titanSuite.revealedVaultId == id) null else it.titanSuite.revealedVaultId,
                        revealedPlaintext = if (it.titanSuite.revealedVaultId == id) null else it.titanSuite.revealedPlaintext,
                        error = null
                    ))
                }
            } catch (e: Exception) {
                mutable.update { it.copy(titanSuite = it.titanSuite.copy(error = e.message ?: "Vault delete failed")) }
            }
        }
    }

    fun importTitanTotp(rawInput: String, label: String) {
        mutable.update { it.copy(titanSuite = it.titanSuite.copy(busy = true, error = null)) }
        viewModelScope.launch(Dispatchers.Default) {
            try {
                TitanM2HardwareEngine.importTotpIntoHardware(appContext, rawInput, label)
                val live = TitanM2HardwareEngine.computeLiveTotps(appContext)
                mutable.update { it.copy(titanSuite = it.titanSuite.copy(busy = false, totpCodes = live, error = null)) }
            } catch (e: Exception) {
                mutable.update { it.copy(titanSuite = it.titanSuite.copy(busy = false, error = e.message ?: "TOTP import failed")) }
            }
        }
    }

    fun refreshTitanTotpCodes() {
        if (mutable.value.titanSuite.totpCodes.isEmpty()) return
        viewModelScope.launch(Dispatchers.Default) {
            val live = TitanM2HardwareEngine.computeLiveTotps(appContext)
            mutable.update { it.copy(titanSuite = it.titanSuite.copy(totpCodes = live)) }
        }
    }

    fun deleteTitanTotp(id: String) {
        viewModelScope.launch(Dispatchers.Default) {
            try {
                TitanM2HardwareEngine.deleteTotpAccount(appContext, id)
                val live = TitanM2HardwareEngine.computeLiveTotps(appContext)
                mutable.update { it.copy(titanSuite = it.titanSuite.copy(totpCodes = live, error = null)) }
            } catch (e: Exception) {
                mutable.update { it.copy(titanSuite = it.titanSuite.copy(error = e.message ?: "TOTP delete failed")) }
            }
        }
    }

    fun initTitanOpenSshIdentity() {
        mutable.update { it.copy(titanSuite = it.titanSuite.copy(busy = true, error = null)) }
        viewModelScope.launch(Dispatchers.Default) {
            try {
                val (sshPub, lvl) = TitanM2HardwareEngine.ensureOpenSshIdentity(appContext)
                mutable.update { it.copy(titanSuite = it.titanSuite.copy(busy = false, openSshPublicKey = sshPub, identityKeyLevel = lvl, error = null)) }
            } catch (e: Exception) {
                mutable.update { it.copy(titanSuite = it.titanSuite.copy(busy = false, error = "Identity key error: ${e.message}")) }
            }
        }
    }

    fun rotateTitanOpenSshIdentity() {
        mutable.update { it.copy(titanSuite = it.titanSuite.copy(busy = true, error = null)) }
        viewModelScope.launch(Dispatchers.Default) {
            try {
                val (sshPub, lvl) = TitanM2HardwareEngine.rotateOpenSshIdentity(appContext)
                mutable.update {
                    it.copy(titanSuite = it.titanSuite.copy(
                        busy = false,
                        openSshPublicKey = sshPub,
                        identityKeyLevel = lvl,
                        signedMessageResult = "Rotated! Brand-new EC P-256 identity key minted inside $lvl.",
                        signedFieldReportBundle = "",
                        error = null
                    ))
                }
            } catch (e: Exception) {
                mutable.update { it.copy(titanSuite = it.titanSuite.copy(busy = false, error = "Key rotation error: ${e.message}")) }
            }
        }
    }

    fun rotateTitanEcdhKey() {
        mutable.update { it.copy(titanSuite = it.titanSuite.copy(busy = true, error = null)) }
        viewModelScope.launch(Dispatchers.Default) {
            try {
                val (myPub, lvl) = TitanM2HardwareEngine.rotateEcdhKey(appContext)
                mutable.update {
                    it.copy(titanSuite = it.titanSuite.copy(
                        busy = false,
                        ecdhPublicKeyB64 = myPub,
                        ecdhKeyLevel = lvl,
                        ecdhResult = "Rotated! Brand-new ECDH P-256 keypair minted inside $lvl.",
                        error = null
                    ))
                }
            } catch (e: Exception) {
                mutable.update { it.copy(titanSuite = it.titanSuite.copy(busy = false, error = "ECDH rotation error: ${e.message}")) }
            }
        }
    }

    fun signMessageWithTitan(msg: String) {
        if (msg.isBlank()) return
        mutable.update { it.copy(titanSuite = it.titanSuite.copy(busy = true, error = null)) }
        viewModelScope.launch(Dispatchers.Default) {
            try {
                val (sshPub, lvl) = TitanM2HardwareEngine.ensureOpenSshIdentity(appContext)
                val (sigB64, ms, valid) = TitanM2HardwareEngine.signPayloadWithIdentity(appContext, msg)
                mutable.update {
                    it.copy(titanSuite = it.titanSuite.copy(
                        busy = false,
                        openSshPublicKey = sshPub,
                        identityKeyLevel = lvl,
                        signedMessageResult = "Signed in $lvl (${"%.1f".format(ms)} ms · Verify ${if (valid) "VALID ✓" else "FAIL"}):\n$sigB64",
                        error = null
                    ))
                }
            } catch (e: Exception) {
                mutable.update { it.copy(titanSuite = it.titanSuite.copy(busy = false, error = "Sign error: ${e.message}")) }
            }
        }
    }

    fun signLatestFieldSnapshotInTitan() {
        val snap = mutable.value.notebook.snapshots.firstOrNull()
            ?: FieldSnapshotNotebook.createSnapshot(mutable.value, "Live Forensic Capture")
        mutable.update { it.copy(titanSuite = it.titanSuite.copy(busy = true, error = null)) }
        viewModelScope.launch(Dispatchers.Default) {
            try {
                val bundle = TitanM2HardwareEngine.buildSignedFieldBundle(appContext, snap)
                val (sshPub, lvl) = TitanM2HardwareEngine.ensureOpenSshIdentity(appContext)
                mutable.update {
                    it.copy(titanSuite = it.titanSuite.copy(
                        busy = false,
                        openSshPublicKey = sshPub,
                        identityKeyLevel = lvl,
                        signedFieldReportBundle = bundle,
                        error = null
                    ))
                }
            } catch (e: Exception) {
                mutable.update { it.copy(titanSuite = it.titanSuite.copy(busy = false, error = "Forensic sign error: ${e.message}")) }
            }
        }
    }

    fun runTitanEcdh(peerPubB64: String?) {
        mutable.update { it.copy(titanSuite = it.titanSuite.copy(busy = true, error = null)) }
        viewModelScope.launch(Dispatchers.Default) {
            try {
                val (myPub, lvl) = TitanM2HardwareEngine.ensureEcdhKey(appContext)
                val (resText, _) = TitanM2HardwareEngine.deriveEcdhSharedSecret(appContext, peerPubB64)
                mutable.update {
                    it.copy(titanSuite = it.titanSuite.copy(
                        busy = false,
                        ecdhPublicKeyB64 = myPub,
                        ecdhKeyLevel = lvl,
                        ecdhResult = resText,
                        error = null
                    ))
                }
            } catch (e: Exception) {
                mutable.update { it.copy(titanSuite = it.titanSuite.copy(busy = false, error = "ECDH error: ${e.message}")) }
            }
        }
    }

    fun refreshSilicon() {
        mutable.update {
            it.copy(
                wifiAware = if (it.wifiAware.active) it.wifiAware else wifiAwareMonitor.inspectHardware(),
                netToolkit = NetworkDiagnosticsToolkit.inspectActiveNetwork(appContext),
                usbAudio = UsbAudioInspector.inspect(appContext),
                silicon = PixelSiliconProbe.inspect(appContext)
            )
        }
    }

    // --- Blue-Team Defensive Security Audit Suite ---
    fun runTlsAudit(host: String) {
        mutable.update {
            it.copy(blueTeam = it.blueTeam.copy(
                tlsHostInput = host,
                tls = it.blueTeam.tls.copy(host = host, running = true, status = "Performing passive TLS handshake…", error = null)
            ))
        }
        trackNetworkJob {
            val report = BlueTeamSecurityEngine.auditTls(host)
            mutable.update { it.copy(blueTeam = it.blueTeam.copy(tls = report)) }
        }
    }

    fun runHttpHeaderAudit(url: String, allowPrivateTargets: Boolean = false) {
        mutable.update {
            it.copy(blueTeam = it.blueTeam.copy(
                httpUrlInput = url,
                http = it.blueTeam.http.copy(targetUrl = url, running = true, status = "Fetching response headers (read-only)…", error = null)
            ))
        }
        trackNetworkJob {
            val report = BlueTeamSecurityEngine.auditHttpHeaders(url, allowPrivateTargets = allowPrivateTargets)
            mutable.update { it.copy(blueTeam = it.blueTeam.copy(http = report)) }
        }
    }

    fun runDnsHygieneAudit(domain: String) {
        mutable.update {
            it.copy(blueTeam = it.blueTeam.copy(
                dnsDomainInput = domain,
                dns = it.blueTeam.dns.copy(domain = domain, running = true, status = "Querying SPF, DMARC, CAA & DNSSEC via DoH…", error = null)
            ))
        }
        trackNetworkJob {
            val report = BlueTeamSecurityEngine.auditDnsHygiene(domain)
            mutable.update { it.copy(blueTeam = it.blueTeam.copy(dns = report)) }
        }
    }

    fun inspectJwtOffline(token: String) {
        val result = BlueTeamOfflineAuditor.inspectJwt(token)
        mutable.update { it.copy(blueTeam = it.blueTeam.copy(jwtInput = token, jwt = result)) }
    }

    fun analyzePasswordOffline(password: String) {
        val result = BlueTeamOfflineAuditor.analyzePasswordStrength(password)
        mutable.update { it.copy(blueTeam = it.blueTeam.copy(entropy = result)) }
    }

    fun refreshDevicePosture() {
        val posture = BlueTeamOfflineAuditor.auditDevicePosture(appContext)
        mutable.update { it.copy(blueTeam = it.blueTeam.copy(posture = posture)) }
    }

    // --- NetOps / IT Engineering Suite (Tier 1 + Tier 2) ---
    fun updateIpv4Cidr(input: String) {
        mutable.update { it.copy(netOps = it.netOps.copy(cidrInput = input, ipv4Result = NetOpsCalculators.calculateIpv4Cidr(input))) }
    }

    fun updateIpv6Prefix(input: String) {
        mutable.update { it.copy(netOps = it.netOps.copy(ipv6Input = input, ipv6Result = NetOpsCalculators.calculateIpv6(input))) }
    }

    fun updateMacConvert(input: String) {
        mutable.update { it.copy(netOps = it.netOps.copy(macInput = input, macResult = NetOpsCalculators.convertMac(input))) }
    }

    fun searchItReference(query: String) {
        mutable.update { it.copy(netOps = it.netOps.copy(refQuery = query, refMatches = NetOpsCalculators.searchReference(query))) }
    }

    fun runSplitLatencyProbe(ispTarget: String) {
        mutable.update {
            it.copy(netOps = it.netOps.copy(splitLatency = it.netOps.splitLatency.copy(
                running = true, ispTarget = ispTarget, status = "Probing Local Gateway & $ispTarget (8 rounds)…", error = null
            )))
        }
        trackNetworkJob {
            val report = NetOpsNetworkEngine.probeSplitLatency(appContext, ispTarget)
            mutable.update { it.copy(netOps = it.netOps.copy(splitLatency = report)) }
        }
    }

    fun runHttpWaterfallProbe(url: String) {
        mutable.update {
            it.copy(netOps = it.netOps.copy(waterfall = HttpWaterfallReport(running = true, url = url)))
        }
        trackNetworkJob {
            val report = NetOpsNetworkEngine.probeHttpWaterfall(url)
            mutable.update { it.copy(netOps = it.netOps.copy(waterfall = report)) }
        }
    }

    fun runLocalServiceDiscovery() {
        mutable.update {
            it.copy(netOps = it.netOps.copy(discovery = it.netOps.discovery.copy(
                running = true, status = "Listening for mDNS/Bonjour & SSDP/UPnP on local LAN (3.5s)…", error = null
            )))
        }
        trackNetworkJob {
            val report = NetOpsNetworkEngine.discoverLocalServices(appContext)
            mutable.update { it.copy(netOps = it.netOps.copy(discovery = report)) }
        }
    }

    fun runPublicEgressInspect() {
        mutable.update {
            it.copy(netOps = it.netOps.copy(egress = it.netOps.egress.copy(running = true, status = "Checking Public IP, ASN & CGNAT…", error = null)))
        }
        trackNetworkJob {
            val report = NetOpsNetworkEngine.inspectPublicEgress(appContext)
            mutable.update { s -> s.copy(netOps = s.netOps.copy(egress = report.copy(rdapQuery = s.netOps.egress.rdapQuery, rdapSummary = s.netOps.egress.rdapSummary))) }
        }
    }

    fun runRdapLookup(query: String) {
        mutable.update {
            it.copy(netOps = it.netOps.copy(egress = it.netOps.egress.copy(running = true, rdapQuery = query, rdapSummary = "Querying RDAP…")))
        }
        trackNetworkJob {
            val summary = NetOpsNetworkEngine.queryRdap(query)
            mutable.update { s -> s.copy(netOps = s.netOps.copy(egress = s.netOps.egress.copy(running = false, rdapSummary = summary))) }
        }
    }

    fun sendWolPacket(mac: String) {
        trackNetworkJob {
            val status = NetOpsNetworkEngine.sendWolMagicPacket(appContext, mac)
            mutable.update { s -> s.copy(netOps = s.netOps.copy(wol = s.netOps.wol.copy(lastStatus = status))) }
        }
    }

    fun saveWolProfile(name: String, mac: String) {
        val conv = NetOpsCalculators.convertMac(mac)
        if (!conv.valid) {
            mutable.update { s -> s.copy(netOps = s.netOps.copy(wol = s.netOps.wol.copy(lastStatus = conv.error ?: "Invalid MAC"))) }
            return
        }
        val next = (listOf(WolHostProfile(name.trim(), conv.colonFormat)) +
            mutable.value.netOps.wol.savedHosts.filterNot { it.mac.equals(conv.colonFormat, true) }).take(24)
        NetOpsNetworkEngine.saveWolHosts(appContext, next)
        mutable.update { s -> s.copy(netOps = s.netOps.copy(wol = s.netOps.wol.copy(savedHosts = next, lastStatus = "Saved WoL host: $name (${conv.colonFormat})"))) }
    }

    fun removeWolProfile(mac: String) {
        val next = mutable.value.netOps.wol.savedHosts.filterNot { it.mac.equals(mac, true) }
        NetOpsNetworkEngine.saveWolHosts(appContext, next)
        mutable.update { s -> s.copy(netOps = s.netOps.copy(wol = s.netOps.wol.copy(savedHosts = next, lastStatus = "Removed saved WoL host $mac"))) }
    }

    fun runNtpDriftCheck(server: String) {
        mutable.update {
            it.copy(netOps = it.netOps.copy(ntp = NtpDriftReport(running = true, server = server, status = "Querying $server on UDP 123…")))
        }
        trackNetworkJob {
            val report = NetOpsNetworkEngine.checkNtpDrift(server)
            mutable.update { s -> s.copy(netOps = s.netOps.copy(ntp = report)) }
        }
    }

    fun runTcpBannerGrab(host: String, port: Int) {
        mutable.update {
            it.copy(netOps = it.netOps.copy(banner = TcpBannerReport(running = true, host = host, port = port, status = "Connecting to $host:$port…")))
        }
        trackNetworkJob {
            val report = NetOpsNetworkEngine.grabTcpBanner(host, port)
            mutable.update { s -> s.copy(netOps = s.netOps.copy(banner = report)) }
        }
    }

    // --- Heterogeneous Tensor G5 TPU (6 Engines) + 8-Core ARMv9 CPU Suite ---
    fun runSixEngineTpuVsCpuDuel() {
        if (mutable.value.computeCenter.duelRunning) return
        // Exclusive Tensor G5 NPU arbitration: stop live TPU streams before full 6-engine NPU duel
        stopAcoustic()
        stopVibration()
        mutable.update { s -> s.copy(computeCenter = s.computeCenter.copy(duelRunning = true, duelStatus = "Running 6-Engine Tensor G5 NPU vs ARMv9 CPU XNNPACK duel…")) }
        viewModelScope.launch(Dispatchers.Default) {
            val (status, summary, rows) = HeterogeneousComputeEngine.runSixEngineTpuVsCpuDuel(appContext)
            mutable.update { s ->
                s.copy(computeCenter = s.computeCenter.copy(duelRunning = false, duelStatus = status, duelSummary = summary, duelRows = rows))
            }
        }
    }

    fun runCpuComputeSuite() {
        if (mutable.value.computeCenter.cpuBench.running) return
        mutable.update { s -> s.copy(computeCenter = s.computeCenter.copy(cpuBench = s.computeCenter.cpuBench.copy(running = true, status = "Running 8-core 4096-pt FFT + SHA-256 + AES-256-GCM…"))) }
        viewModelScope.launch(Dispatchers.Default) {
            val res = HeterogeneousComputeEngine.runCpuComputeSuite()
            mutable.update { s -> s.copy(computeCenter = s.computeCenter.copy(cpuBench = res)) }
        }
    }

    fun refreshCpuTopology() {
        val cores = HeterogeneousComputeEngine.readCpuTopology()
        mutable.update { s -> s.copy(computeCenter = s.computeCenter.copy(cpuBench = s.computeCenter.cpuBench.copy(cores = cores))) }
    }

    fun runFastParallelLanSweep() {
        if (mutable.value.computeCenter.fastSweep.running) return
        mutable.update { s -> s.copy(computeCenter = s.computeCenter.copy(fastSweep = s.computeCenter.fastSweep.copy(running = true, status = "Sweeping /24 subnet across 8 CPU cores…", error = null))) }
        trackNetworkJob {
            val res = HeterogeneousComputeEngine.runFastParallelLanSweep(appContext)
            mutable.update { s -> s.copy(computeCenter = s.computeCenter.copy(fastSweep = res)) }
        }
    }

    fun runEnvFusionTpu() {
        if (mutable.value.envFusionBusy) return
        mutable.update { it.copy(envFusionBusy = true) }
        val snap = mutable.value
        viewModelScope.launch(Dispatchers.Default) {
            val features = dev.paulinotech.atlas.tpu.AtlasTpuEngines.extractEnvFusionFeatures(
                emf = snap.emf,
                thermal = snap.thermalPower,
                optical = snap.opticalEnv,
                vib = snap.vibration,
                splDb = snap.spl.splDb.takeIf { it > 0f }
            )
            val res = dev.paulinotech.atlas.tpu.AtlasTpuEngines.runOneShot(
                context = appContext,
                engineTitle = "Multi-Sensor Fusion Brain",
                g5Asset = dev.paulinotech.atlas.tpu.AtlasTpuEngines.ENV_G5,
                cpuAsset = dev.paulinotech.atlas.tpu.AtlasTpuEngines.ENV_CPU,
                cachePrefix = "atlas_env_fusion",
                features = features,
                labels = dev.paulinotech.atlas.tpu.AtlasTpuEngines.ENV_LABELS,
                primaryScoreLabel = "EMI Index",
                secondaryScoreLabel = "Anomaly"
            )
            mutable.update { it.copy(envFusionTpu = res, envFusionBusy = false) }
        }
    }

    fun runNetOpsTriageTpu() {
        if (mutable.value.netOpsTpuBusy) return
        mutable.update { it.copy(netOpsTpuBusy = true) }
        val snap = mutable.value
        viewModelScope.launch(Dispatchers.Default) {
            val features = dev.paulinotech.atlas.tpu.AtlasTpuEngines.extractNetOpsFeatures(snap.netOps, snap.blueTeam)
            val res = dev.paulinotech.atlas.tpu.AtlasTpuEngines.runOneShot(
                context = appContext,
                engineTitle = "NetOps & Security Brain",
                g5Asset = dev.paulinotech.atlas.tpu.AtlasTpuEngines.NETOPS_G5,
                cpuAsset = dev.paulinotech.atlas.tpu.AtlasTpuEngines.NETOPS_CPU,
                cachePrefix = "atlas_netops_tpu",
                features = features,
                labels = dev.paulinotech.atlas.tpu.AtlasTpuEngines.NETOPS_LABELS,
                primaryScoreLabel = "Net Health",
                secondaryScoreLabel = "Hardening"
            )
            mutable.update { it.copy(netOpsTpu = res, netOpsTpuBusy = false) }
        }
    }

    // --- Arduino Uno R3 USB-C OTG Hardware Probe Extension ---
    fun scanArduinoUsb() {
        val devs = arduinoBridge.scanDevices()
        val msg = if (devs.isEmpty()) "No USB-C OTG serial device detected. Connect Arduino Uno R3 with a USB-C OTG cable/adapter."
        else "Found ${devs.size} USB-C device(s): ${devs.joinToString { "${it.recognizedAs} (${it.vidPid})" }}"
        mutable.update { it.copy(arduino = it.arduino.copy(detectedDevices = devs, status = msg, error = null)) }
    }

    fun requestArduinoPermission(deviceName: String) {
        arduinoBridge.requestPermission(deviceName)
        mutable.update { it.copy(arduino = it.arduino.copy(status = "Requested Android USB Host permission — tap 'Allow', then tap 'Scan USB-C OTG'.")) }
    }

    fun connectArduino(deviceName: String) {
        if (mutable.value.arduino.connecting) return
        mutable.update { it.copy(arduino = it.arduino.copy(connecting = true, error = null, status = "Opening 115200 8N1 & syncing ATmega328P…")) }
        viewModelScope.launch(Dispatchers.IO) {
            val res = arduinoBridge.connect(deviceName)
            res.fold(
                onSuccess = { msg ->
                    mutable.update {
                        it.copy(arduino = it.arduino.copy(
                            connected = true,
                            connecting = false,
                            deviceLabel = deviceName,
                            trustBadge = arduinoBridge.lastConnectedTrustBadge,
                            status = msg,
                            error = null
                        ))
                    }
                    arduinoRefreshAll()
                },
                onFailure = { err ->
                    mutable.update { it.copy(arduino = it.arduino.copy(connected = false, connecting = false, error = err.message ?: err.javaClass.simpleName, status = "Connection failed")) }
                }
            )
        }
    }

    fun disconnectArduino() {
        arduinoBridge.disconnect()
        mutable.update {
            it.copy(arduino = it.arduino.copy(
                connected = false,
                connecting = false,
                trustBadge = "",
                eepromDecryptedText = null,
                status = "Disconnected Arduino Uno R3.",
                detectedDevices = arduinoBridge.scanDevices()
            ))
        }
    }

    fun arduinoRefreshAll() {
        viewModelScope.launch(Dispatchers.IO) {
            val infoLine = arduinoBridge.sendAndReadLine("INFO")
            val adcLine = arduinoBridge.sendAndReadLine("ADC")
            val digLine = arduinoBridge.sendAndReadLine("DIG")
            val info = infoLine?.let { ArduinoUnoProtocol.parseInfo(it) }
            val adc = adcLine?.let { ArduinoUnoProtocol.parseAdc(it) }
            val dig = digLine?.let { ArduinoUnoProtocol.parseDig(it) }
            mutable.update { s ->
                s.copy(arduino = s.arduino.copy(
                    firmware = info?.fw ?: s.arduino.firmware,
                    vccMv = info?.vccMv ?: adc?.first ?: s.arduino.vccMv,
                    dieTempC = info?.tempC ?: s.arduino.dieTempC,
                    uptimeMs = info?.uptimeMs ?: s.arduino.uptimeMs,
                    adcMillivolts = adc?.second ?: s.arduino.adcMillivolts,
                    digitalStates = dig ?: s.arduino.digitalStates,
                    terminalLines = (listOfNotNull(infoLine, adcLine, digLine) + s.arduino.terminalLines).take(30)
                ))
            }
        }
    }

    fun arduinoReadAdc() {
        viewModelScope.launch(Dispatchers.IO) {
            val line = arduinoBridge.sendAndReadLine("ADC") ?: return@launch
            val parsed = ArduinoUnoProtocol.parseAdc(line) ?: return@launch
            mutable.update { s ->
                s.copy(arduino = s.arduino.copy(vccMv = parsed.first ?: s.arduino.vccMv, adcMillivolts = parsed.second,
                    terminalLines = (listOf("< $line") + s.arduino.terminalLines).take(30)))
            }
        }
    }

    fun arduinoCaptureScope(channel: Int) {
        viewModelScope.launch(Dispatchers.IO) {
            val line = arduinoBridge.sendAndReadLine("SCOPE $channel", timeoutMs = 2_000) ?: return@launch
            val parsed = ArduinoUnoProtocol.parseScope(line) ?: return@launch
            mutable.update { s ->
                s.copy(arduino = s.arduino.copy(scopeChannel = parsed.channel, scopeDtUs = parsed.dtUs, vccMv = parsed.vccMv ?: s.arduino.vccMv,
                    scopeSamples = parsed.samples, terminalLines = (listOf("> SCOPE $channel", "< 64 samples @ ${parsed.dtUs} us/pt") + s.arduino.terminalLines).take(30)))
            }
        }
    }

    fun arduinoReadDigital() {
        viewModelScope.launch(Dispatchers.IO) {
            val line = arduinoBridge.sendAndReadLine("DIG") ?: return@launch
            val parsed = ArduinoUnoProtocol.parseDig(line) ?: return@launch
            mutable.update { s -> s.copy(arduino = s.arduino.copy(digitalStates = parsed, terminalLines = (listOf("< $line") + s.arduino.terminalLines).take(30))) }
        }
    }

    fun arduinoSetPin(pin: Int, mode: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val resp = arduinoBridge.sendAndReadLine("PIN $pin $mode")
            val dig = arduinoBridge.sendAndReadLine("DIG")?.let { ArduinoUnoProtocol.parseDig(it) }
            mutable.update { s ->
                s.copy(arduino = s.arduino.copy(digitalStates = dig ?: s.arduino.digitalStates,
                    terminalLines = (listOfNotNull(resp?.let { "< $it" }, "> PIN $pin $mode") + s.arduino.terminalLines).take(30)))
            }
        }
    }

    fun arduinoSetPwm(pin: Int, duty: Int) {
        viewModelScope.launch(Dispatchers.IO) {
            val resp = arduinoBridge.sendAndReadLine("PWM $pin $duty")
            mutable.update { s -> s.copy(arduino = s.arduino.copy(terminalLines = (listOfNotNull(resp?.let { "< $it" }, "> PWM $pin $duty") + s.arduino.terminalLines).take(30))) }
        }
    }

    fun arduinoSetTone(pin: Int, hz: Int) {
        viewModelScope.launch(Dispatchers.IO) {
            val resp = arduinoBridge.sendAndReadLine("TONE $pin $hz")
            mutable.update { s -> s.copy(arduino = s.arduino.copy(terminalLines = (listOfNotNull(resp?.let { "< $it" }, "> TONE $pin $hz") + s.arduino.terminalLines).take(30))) }
        }
    }

    fun arduinoMeasureFreq() {
        viewModelScope.launch(Dispatchers.IO) {
            val line = arduinoBridge.sendAndReadLine("FREQ", timeoutMs = 2_000) ?: return@launch
            val parsed = ArduinoUnoProtocol.parseFreq(line) ?: return@launch
            mutable.update { s ->
                s.copy(arduino = s.arduino.copy(freqHz = parsed.hz, freqHighUs = parsed.highUs, freqLowUs = parsed.lowUs, freqDutyPct = parsed.dutyPct,
                    terminalLines = (listOf("< $line") + s.arduino.terminalLines).take(30)))
            }
        }
    }

    fun arduinoScanI2c() {
        viewModelScope.launch(Dispatchers.IO) {
            val line = arduinoBridge.sendAndReadLine("I2C", timeoutMs = 2_500) ?: return@launch
            val list = ArduinoUnoProtocol.parseI2c(line) ?: emptyList()
            mutable.update { s ->
                s.copy(arduino = s.arduino.copy(i2cDevices = list, i2cScanned = true,
                    terminalLines = (listOf("< $line") + s.arduino.terminalLines).take(30)))
            }
        }
    }

    fun arduinoBlink(times: Int) {
        viewModelScope.launch(Dispatchers.IO) {
            val resp = arduinoBridge.sendAndReadLine("BLINK $times", timeoutMs = 3_000)
            mutable.update { s -> s.copy(arduino = s.arduino.copy(terminalLines = (listOfNotNull(resp?.let { "< $it" }, "> BLINK $times") + s.arduino.terminalLines).take(30))) }
        }
    }

    fun arduinoCaptureTurboScope(channel: Int) {
        viewModelScope.launch(Dispatchers.IO) {
            val line = arduinoBridge.sendAndReadLine("TSCOPE $channel", timeoutMs = 2_500) ?: return@launch
            val parsed = ArduinoUnoProtocol.parseTurboScopeWithFft(line) ?: return@launch
            mutable.update { s ->
                s.copy(arduino = s.arduino.copy(
                    scopeChannel = parsed.channel,
                    vccMv = parsed.vccMv,
                    turboScope = parsed,
                    terminalLines = (listOf("< TSCOPE A${parsed.channel} @ ${parsed.sampleRateHz} Hz (Vpp=${"%.2f".format(parsed.peakToPeakVolts)}V)", "> TSCOPE $channel") + s.arduino.terminalLines).take(30)
                ))
            }
        }
    }

    fun arduinoCaptureLogic(trigMode: Int, trigPin: Int, delayUs: Int) {
        viewModelScope.launch(Dispatchers.IO) {
            val line = arduinoBridge.sendAndReadLine("LOGIC $trigMode $trigPin $delayUs", timeoutMs = 3_000) ?: return@launch
            val parsed = ArduinoUnoProtocol.parseLogic(line) ?: return@launch
            mutable.update { s ->
                s.copy(arduino = s.arduino.copy(
                    logicCapture = parsed,
                    terminalLines = (listOf("< LOGIC 256 frames @ ${parsed.dtNs} ns/pt (trig=${parsed.triggered})", "> LOGIC $trigMode $trigPin $delayUs") + s.arduino.terminalLines).take(30)
                ))
            }
        }
    }

    fun arduinoCheckCable() {
        viewModelScope.launch(Dispatchers.IO) {
            val line = arduinoBridge.sendAndReadLine("CABLE", timeoutMs = 2_000) ?: return@launch
            val parsed = ArduinoUnoProtocol.parseCable(line) ?: return@launch
            mutable.update { s ->
                s.copy(arduino = s.arduino.copy(cableResult = parsed, terminalLines = (listOf("< $line", "> CABLE") + s.arduino.terminalLines).take(30)))
            }
        }
    }

    fun arduinoDetectBaud() {
        viewModelScope.launch(Dispatchers.IO) {
            val line = arduinoBridge.sendAndReadLine("BAUD", timeoutMs = 2_500) ?: return@launch
            val parsed = ArduinoUnoProtocol.parseBaud(line) ?: return@launch
            mutable.update { s ->
                s.copy(arduino = s.arduino.copy(baudResult = parsed, terminalLines = (listOf("< $line", "> BAUD") + s.arduino.terminalLines).take(30)))
            }
        }
    }

    fun arduinoProbeSpiId() {
        viewModelScope.launch(Dispatchers.IO) {
            val line = arduinoBridge.sendAndReadLine("SPIID", timeoutMs = 2_000) ?: return@launch
            val parsed = ArduinoUnoProtocol.parseSpiId(line) ?: return@launch
            mutable.update { s ->
                s.copy(arduino = s.arduino.copy(spiIdResult = parsed, terminalLines = (listOf("< $line", "> SPIID") + s.arduino.terminalLines).take(30)))
            }
        }
    }

    fun arduinoWriteTitanEeprom(plaintext: String) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val (hex, level) = TitanM2HardwareEngine.encryptHexForExternalVault(appContext, plaintext)
                val resp = arduinoBridge.sendAndReadLine("EEWRITE $hex", timeoutMs = 3_000)
                val status = if (resp?.startsWith("OK EEWRITE") == true) {
                    "Encrypted in $level (AES-256-GCM) & stored in Uno EEPROM ($resp)."
                } else "EEPROM write reply: ${resp ?: "no response"}"
                mutable.update { s ->
                    s.copy(arduino = s.arduino.copy(eepromStatus = status, eepromDecryptedText = null,
                        terminalLines = (listOf("< ${resp ?: "err"}", "> EEWRITE (${hex.length / 2}B ciphertext)") + s.arduino.terminalLines).take(30)))
                }
            } catch (e: Exception) {
                mutable.update { s -> s.copy(arduino = s.arduino.copy(eepromStatus = "Encrypt/Write failed: ${e.message}")) }
            }
        }
    }

    fun arduinoReadTitanEeprom() {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val line = arduinoBridge.sendAndReadLine("EEREAD", timeoutMs = 2_500)
                val hex = line?.let { ArduinoUnoProtocol.parseEeRead(it) }
                if (hex.isNullOrEmpty()) {
                    mutable.update { s -> s.copy(arduino = s.arduino.copy(eepromStatus = "Uno EEPROM dead-drop is currently empty.", eepromDecryptedText = null)) }
                    return@launch
                }
                val (pt, level) = TitanM2HardwareEngine.decryptHexFromExternalVault(appContext, hex)
                mutable.update { s ->
                    s.copy(arduino = s.arduino.copy(
                        eepromStatus = "Read ${hex.length / 2}B from Uno EEPROM & decrypted cleanly via $level.",
                        eepromDecryptedText = pt,
                        terminalLines = (listOf("< EEREAD (${hex.length / 2}B decrypted)", "> EEREAD") + s.arduino.terminalLines).take(30)
                    ))
                }
            } catch (e: Exception) {
                mutable.update { s -> s.copy(arduino = s.arduino.copy(eepromStatus = "Decrypt failed (wrong Pixel/key or corrupt EEPROM): ${e.message}", eepromDecryptedText = null)) }
            }
        }
    }

    fun arduinoWipeEeprom() {
        viewModelScope.launch(Dispatchers.IO) {
            val resp = arduinoBridge.sendAndReadLine("EEWIPE", timeoutMs = 3_000)
            mutable.update { s ->
                s.copy(arduino = s.arduino.copy(
                    eepromStatus = resp ?: "EEPROM wipe sent.",
                    eepromDecryptedText = null,
                    terminalLines = (listOfNotNull(resp?.let { "< $it" }, "> EEWIPE") + s.arduino.terminalLines).take(30)
                ))
            }
        }
    }

    fun arduinoAlert(mode: Int) {
        viewModelScope.launch(Dispatchers.IO) {
            val resp = arduinoBridge.sendAndReadLine("ALERT $mode", timeoutMs = 2_000)
            mutable.update { s -> s.copy(arduino = s.arduino.copy(terminalLines = (listOfNotNull(resp?.let { "< $it" }, "> ALERT $mode") + s.arduino.terminalLines).take(30))) }
        }
    }

    fun arduinoSendRaw(cmd: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val resp = arduinoBridge.sendAndReadLine(cmd, timeoutMs = 2_000) ?: "(no reply)"
            mutable.update { s -> s.copy(arduino = s.arduino.copy(terminalLines = (listOf("< $resp", "> $cmd") + s.arduino.terminalLines).take(30))) }
        }
    }

    fun stopAll() {
        cancelAllActiveNetworkJobs("Stopped by Hardware Lab shutdown")
        arduinoBridge.disconnect()
        stopEmf()
        stopAcoustic()
        stopGnss()
        stopBeacon()
        stopOpticalEnv()
        stopVibration()
        stopTone()
        stopMorse()
        stopWifiAware()
        stopRanging()
        stopIrDetector()
        stopThermalPower()
        stopCompass()
        stopTripwire()
        stopQrScan()
        stopSplMeter()
        benchJob?.cancel()
        benchJob = null
    }

    private fun openAudioTpuLocked(): Boolean {
        if (audioBackend.kind != TpuBackendKind.UNLOADED) return true
        val g5 = ensureAsset(AcousticSpectrumMath.G5_ASSET, "atlas_audio_g5.tflite")
        val cpu = ensureAsset(AcousticSpectrumMath.CPU_ASSET, "atlas_audio_cpu.tflite")
        return audioBackend.open(appContext, g5.absolutePath, cpu.absolutePath)
    }

    private fun openVibrationTpuLocked(): Boolean {
        if (vibBackend.kind != TpuBackendKind.UNLOADED) return true
        val g5 = ensureAsset(VibrationFftAnalyzer.G5_ASSET, "atlas_vib_v2_g5.tflite")
        val cpu = ensureAsset(VibrationFftAnalyzer.CPU_ASSET, "atlas_vib_v2_cpu.tflite")
        return vibBackend.open(appContext, g5.absolutePath, cpu.absolutePath)
    }

    private fun ensureAsset(assetPath: String, fileName: String): File {
        val dir = File(appContext.filesDir, "atlas_tpu").apply { mkdirs() }
        val dst = File(dir, fileName)
        if (dst.exists() && dst.length() > 1024L) return dst
        try {
            appContext.assets.open(assetPath).use { inp -> dst.outputStream().use { out -> inp.copyTo(out) } }
        } catch (_: Exception) {}
        return dst
    }

    override fun onCleared() {
        stopAll()
        audioBackend.close()
        vibBackend.close()
    }

    class Factory(private val context: Context) : ViewModelProvider.Factory {
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            require(modelClass.isAssignableFrom(HardwareLabViewModel::class.java))
            @Suppress("UNCHECKED_CAST")
            return HardwareLabViewModel(context.applicationContext) as T
        }
    }
}
