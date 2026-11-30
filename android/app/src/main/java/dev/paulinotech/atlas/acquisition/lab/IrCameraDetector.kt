package dev.paulinotech.atlas.acquisition.lab

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import androidx.compose.runtime.Immutable
import androidx.core.content.ContextCompat
import java.util.concurrent.Executors
import kotlin.math.abs

@Immutable
data class IrDetectorUiState(
    val running: Boolean = false,
    val useFrontCamera: Boolean = true,
    val status: String = "Near-IR (940 nm) camera detector idle (RAM-only, never saves photos)",
    val irPulseScore: Float = 0f,
    val hotspotPeak: Float = 0f,
    val irChromaBias: Float = 0f,
    val peakCellX: Int = -1,
    val peakCellY: Int = -1,
    val detectedLabel: String = "Idle",
    val gridW: Int = IrCameraDetector.GRID_W,
    val gridH: Int = IrCameraDetector.GRID_H,
    val heatmap: List<Float> = List(IrCameraDetector.GRID_W * IrCameraDetector.GRID_H) { 0f },
    val error: String? = null
)

/**
 * Pixel-native Near-IR (850-940 nm) Remote Control & Hidden-IR-LED Detector using Camera2 YUV_420_888 in RAM.
 *
 * Physics: Smartphone CMOS sensors (especially front selfie cameras, which often have slightly softer IR-cut filters)
 * leak 850-940 nm near-IR light into the red & blue Bayer pixels (creating a characteristic purple/magenta U+V bias)
 * and IR remote controls pulse at ~38 kHz which aliases into strong localized frame-to-frame luminance spikes!
 * Strictly RAM-only: zero images or videos are ever written to storage.
 */
class IrCameraDetector(context: Context) {
    private val app = context.applicationContext
    private val camManager = app.getSystemService(CameraManager::class.java)
    private var bgThread: HandlerThread? = null
    private var bgHandler: Handler? = null
    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var imageReader: ImageReader? = null
    private var prevGrid: FloatArray? = null
    private var lastEmitMs = 0L
    @Volatile private var activeFront = true

    fun hasCameraPermission(): Boolean =
        ContextCompat.checkSelfPermission(app, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    fun start(useFrontCamera: Boolean = true, onUpdate: (IrDetectorUiState) -> Unit): Boolean {
        stop()
        activeFront = useFrontCamera
        val mgr = camManager ?: run {
            onUpdate(IrDetectorUiState(running = false, useFrontCamera = useFrontCamera, error = "CameraManager unavailable"))
            return false
        }
        if (!hasCameraPermission()) {
            onUpdate(IrDetectorUiState(running = false, useFrontCamera = useFrontCamera, error = "Grant Camera permission to run live RAM-only Near-IR hotspot detection."))
            return false
        }

        val targetFacing = if (useFrontCamera) CameraCharacteristics.LENS_FACING_FRONT else CameraCharacteristics.LENS_FACING_BACK
        val camId = try {
            mgr.cameraIdList.firstOrNull { id ->
                mgr.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING) == targetFacing
            } ?: mgr.cameraIdList.firstOrNull()
        } catch (_: Exception) { null }

        if (camId == null) {
            onUpdate(IrDetectorUiState(running = false, useFrontCamera = useFrontCamera, error = "No compatible camera sensor found."))
            return false
        }

        onUpdate(
            IrDetectorUiState(
                running = true,
                useFrontCamera = useFrontCamera,
                status = "Opening ${if (useFrontCamera) "Front" else "Rear"} camera for 940 nm Near-IR hotspot scan (RAM-only)…"
            )
        )

        val thread = HandlerThread("AtlasIrCam").apply { start() }
        val handler = Handler(thread.looper)
        bgThread = thread
        bgHandler = handler
        prevGrid = null

        val reader = ImageReader.newInstance(320, 240, ImageFormat.YUV_420_888, 2)
        imageReader = reader
        reader.setOnImageAvailableListener({ r ->
            val img = try { r.acquireLatestImage() } catch (_: Exception) { null } ?: return@setOnImageAvailableListener
            try {
                val now = System.currentTimeMillis()
                if (now - lastEmitMs >= 75L) {
                    lastEmitMs = now
                    val state = analyzeYuvImage(img, activeFront)
                    onUpdate(state)
                }
            } finally {
                try { img.close() } catch (_: Exception) {}
            }
        }, handler)

        return try {
            mgr.openCamera(camId, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    cameraDevice = camera
                    try {
                        val surface = reader.surface
                        val req = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                            addTarget(surface)
                            set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                            set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                        }.build()
                        val cfg = SessionConfiguration(
                            SessionConfiguration.SESSION_REGULAR,
                            listOf(OutputConfiguration(surface)),
                            Executors.newSingleThreadExecutor(),
                            object : CameraCaptureSession.StateCallback() {
                                override fun onConfigured(session: CameraCaptureSession) {
                                    captureSession = session
                                    try {
                                        session.setRepeatingRequest(req, null, handler)
                                    } catch (e: Exception) {
                                        onUpdate(IrDetectorUiState(running = false, useFrontCamera = activeFront, error = e.message))
                                    }
                                }
                                override fun onConfigureFailed(session: CameraCaptureSession) {
                                    onUpdate(IrDetectorUiState(running = false, useFrontCamera = activeFront, error = "Camera IR session config failed."))
                                }
                            }
                        )
                        camera.createCaptureSession(cfg)
                    } catch (e: Exception) {
                        onUpdate(IrDetectorUiState(running = false, useFrontCamera = activeFront, error = e.message))
                        stop()
                    }
                }
                override fun onDisconnected(camera: CameraDevice) { stop() }
                override fun onError(camera: CameraDevice, error: Int) {
                    stop()
                    onUpdate(IrDetectorUiState(running = false, useFrontCamera = activeFront, error = "Camera error code $error"))
                }
            }, handler)
            true
        } catch (sec: SecurityException) {
            stop()
            onUpdate(IrDetectorUiState(running = false, useFrontCamera = useFrontCamera, error = "Camera permission denied."))
            false
        } catch (err: Exception) {
            stop()
            onUpdate(IrDetectorUiState(running = false, useFrontCamera = useFrontCamera, error = err.message ?: err.javaClass.simpleName))
            false
        }
    }

    private fun analyzeYuvImage(image: Image, front: Boolean): IrDetectorUiState {
        val w = image.width
        val h = image.height
        val yPlane = image.planes[0]
        val uPlane = image.planes[1]
        val vPlane = image.planes[2]
        val yBuf = yPlane.buffer
        val uBuf = uPlane.buffer
        val vBuf = vPlane.buffer
        val yRowStride = yPlane.rowStride
        val yPixStride = yPlane.pixelStride
        val uRowStride = uPlane.rowStride
        val uPixStride = uPlane.pixelStride
        val vRowStride = vPlane.rowStride
        val vPixStride = vPlane.pixelStride

        val curGrid = FloatArray(GRID_W * GRID_H)
        val magentaGrid = FloatArray(GRID_W * GRID_H)

        val cellW = (w / GRID_W).coerceAtLeast(1)
        val cellH = (h / GRID_H).coerceAtLeast(1)

        for (gy in 0 until GRID_H) {
            val py = (gy * cellH + cellH / 2).coerceIn(0, h - 1)
            val cy = py / 2
            for (gx in 0 until GRID_W) {
                val px = (gx * cellW + cellW / 2).coerceIn(0, w - 1)
                val cx = px / 2
                val yIdx = py * yRowStride + px * yPixStride
                val uIdx = cy * uRowStride + cx * uPixStride
                val vIdx = cy * vRowStride + cx * vPixStride
                val yVal = if (yIdx in 0 until yBuf.limit()) (yBuf.get(yIdx).toInt() and 0xFF) / 255f else 0f
                val uVal = if (uIdx in 0 until uBuf.limit()) ((uBuf.get(uIdx).toInt() and 0xFF) - 128) / 128f else 0f
                val vVal = if (vIdx in 0 until vBuf.limit()) ((vBuf.get(vIdx).toInt() and 0xFF) - 128) / 128f else 0f
                // Near-IR leaks predominantly into Red+Blue -> positive U and positive V (purple/magenta) + high luma!
                val magScore = if (uVal > 0.04f && vVal > 0.04f) ((uVal + vVal) * 0.5f).coerceIn(0f, 1f) else 0f
                val idx = gy * GRID_W + gx
                curGrid[idx] = yVal
                magentaGrid[idx] = magScore
            }
        }

        val result = scoreIrGrid(curGrid, prevGrid, magentaGrid, front)
        prevGrid = curGrid
        return result
    }

    fun stop() {
        try { captureSession?.close() } catch (_: Exception) {}
        try { cameraDevice?.close() } catch (_: Exception) {}
        try { imageReader?.close() } catch (_: Exception) {}
        try { bgThread?.quitSafely() } catch (_: Exception) {}
        captureSession = null
        cameraDevice = null
        imageReader = null
        bgThread = null
        bgHandler = null
        prevGrid = null
    }

    companion object {
        const val GRID_W = 24
        const val GRID_H = 18

        /** Pure math scoring function (unit-testable without camera hardware). */
        fun scoreIrGrid(curLuma: FloatArray, prevLuma: FloatArray?, magenta: FloatArray, front: Boolean): IrDetectorUiState {
            val n = curLuma.size
            if (n == 0) return IrDetectorUiState(running = true, useFrontCamera = front)
            var sumLuma = 0f
            for (v in curLuma) sumLuma += v
            val avgLuma = sumLuma / n

            var maxPulse = 0f
            var maxHotspot = 0f
            var bestMagenta = 0f
            var peakIdx = -1
            val heat = FloatArray(n)

            for (i in 0 until n) {
                val contrast = (curLuma[i] - avgLuma).coerceAtLeast(0f)
                val pulse = if (prevLuma != null && prevLuma.size == n) abs(curLuma[i] - prevLuma[i]) else 0f
                val mag = if (i < magenta.size) magenta[i] else 0f
                // Composite IR score blends localized contrast, temporal flicker pulse, and purple/magenta Bayer leakage
                val combined = (contrast * 0.85f + pulse * 1.45f + mag * 0.90f).coerceIn(0f, 1f)
                heat[i] = combined
                if (pulse > maxPulse) maxPulse = pulse
                if (combined > maxHotspot) {
                    maxHotspot = combined
                    bestMagenta = mag
                    peakIdx = i
                }
            }

            val px = if (peakIdx >= 0) peakIdx % GRID_W else -1
            val py = if (peakIdx >= 0) peakIdx / GRID_W else -1
            val label = when {
                maxPulse >= 0.28f && maxHotspot >= 0.45f -> "PULSING IR EMITTER / REMOTE DETECTED!"
                bestMagenta >= 0.14f && maxHotspot >= 0.48f -> "Strong Near-IR / Magenta Hotspot"
                maxHotspot >= 0.65f && avgLuma < 0.35f -> "Pinpoint Bright / Potential Hidden IR LED"
                else -> "Scanning — point TV remote or scan dark room"
            }

            return IrDetectorUiState(
                running = true,
                useFrontCamera = front,
                status = "${if (front) "Front" else "Rear"} camera active (RAM-only) · Avg luma ${(avgLuma * 100).toInt()}% · Peak ${(maxHotspot * 100).toInt()}%",
                irPulseScore = maxPulse.coerceIn(0f, 1f),
                hotspotPeak = maxHotspot.coerceIn(0f, 1f),
                irChromaBias = bestMagenta.coerceIn(0f, 1f),
                peakCellX = px,
                peakCellY = py,
                detectedLabel = label,
                gridW = GRID_W,
                gridH = GRID_H,
                heatmap = heat.toList(),
                error = null
            )
        }
    }
}
