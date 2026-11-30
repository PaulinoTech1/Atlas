package dev.paulinotech.atlas.acquisition.optical

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.graphics.Rect
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.MeteringRectangle
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.Surface
import androidx.core.content.ContextCompat
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

data class AcquiredYuvFrame(
    val width: Int,
    val height: Int,
    val sensorOrientationDeg: Int,
    val timestampNanos: Long,
    val receivedElapsedNanos: Long,
    val yPlane: ByteArray,
    val nv21: ByteArray
)

/**
 * Bounded, lifecycle-aware Camera2 rear-camera acquisition engine shared by OAI and BSI.
 *
 * Design guarantees:
 * - Strictly bounded ImageReader (maxImages = 3) + acquireLatestImage() + atomic busy drop
 *   so frames NEVER accumulate while OCR / detection is executing.
 * - Live preview surface optional (works both with TextureView preview and headless analysis).
 * - Supports tap-to-focus, AF state reporting, exposure compensation, macro focus, torch, and dynamic throttling.
 * - Releases camera & background HandlerThread deterministically on stop().
 */
class CameraAcquisition(context: Context) {
    private val app = context.applicationContext
    private val camManager = app.getSystemService(CameraManager::class.java)
    private var bgThread: HandlerThread? = null
    private var bgHandler: Handler? = null
    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var imageReader: ImageReader? = null
    private var previewSurface: Surface? = null
    private var activeCameraId: String? = null
    private var sensorOrientationDeg: Int = 90
    private var activeSensorArray: Rect? = null
    private var aeRangeLower: Int = 0
    private var aeRangeUpper: Int = 0
    private var minFocusDiopters: Float = 0f

    private val running = AtomicBoolean(false)
    private val generation = AtomicLong(0L)
    private val frameBusy = AtomicBoolean(false)
    private val lastAnalyzedMs = AtomicLong(0L)
    private val minFrameIntervalMs = AtomicLong(180L)
    private val framesReceived = AtomicLong(0L)
    private val framesDropped = AtomicLong(0L)
    private val torchEnabled = AtomicBoolean(false)
    private val macroEnabled = AtomicBoolean(false)
    private val exposureComp = AtomicInteger(0)
    @Volatile private var lastAfState: String = "IDLE"

    private var onFrameCallback: ((AcquiredYuvFrame) -> Unit)? = null
    private var onAfStateCallback: ((String) -> Unit)? = null
    private var onStatusCallback: ((Boolean, String, String?) -> Unit)? = null

    fun hasCameraPermission(): Boolean =
        ContextCompat.checkSelfPermission(app, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    fun isRunning(): Boolean = running.get()
    fun receivedFrameCount(): Long = framesReceived.get()
    fun droppedFrameCount(): Long = framesDropped.get()
    fun currentQueueDepth(): Int = if (frameBusy.get()) 1 else 0
    fun currentAfState(): String = lastAfState

    fun setAdaptiveIntervalMs(intervalMs: Long) {
        minFrameIntervalMs.set(intervalMs.coerceIn(66L, 1500L))
    }

    fun setTorch(enabled: Boolean) {
        torchEnabled.set(enabled)
        rebuildRepeatingRequest()
    }

    fun setMacroMode(enabled: Boolean) {
        macroEnabled.set(enabled)
        rebuildRepeatingRequest()
    }

    fun setExposureCompensation(steps: Int) {
        val clamped = steps.coerceIn(aeRangeLower, aeRangeUpper)
        exposureComp.set(clamped)
        rebuildRepeatingRequest()
    }

    fun triggerTapToFocus(normX: Float, normY: Float) {
        val dev = cameraDevice ?: return
        val session = captureSession ?: return
        val handler = bgHandler ?: return
        val rect = activeSensorArray ?: return
        val reader = imageReader ?: return
        val cx = (rect.left + normX.coerceIn(0.05f, 0.95f) * rect.width()).toInt()
        val cy = (rect.top + normY.coerceIn(0.05f, 0.95f) * rect.height()).toInt()
        val halfW = (rect.width() * 0.08f).toInt().coerceAtLeast(40)
        val halfH = (rect.height() * 0.08f).toInt().coerceAtLeast(40)
        val meterRect = Rect(
            (cx - halfW).coerceAtLeast(rect.left),
            (cy - halfH).coerceAtLeast(rect.top),
            (cx + halfW).coerceAtMost(rect.right),
            (cy + halfH).coerceAtMost(rect.bottom)
        )
        try {
            val builder = createBaseRequestBuilder(dev, reader.surface) ?: return
            builder.set(CaptureRequest.CONTROL_AF_REGIONS, arrayOf(MeteringRectangle(meterRect, MeteringRectangle.METERING_WEIGHT_MAX)))
            builder.set(CaptureRequest.CONTROL_AE_REGIONS, arrayOf(MeteringRectangle(meterRect, MeteringRectangle.METERING_WEIGHT_MAX)))
            builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_AUTO)
            builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_START)
            session.capture(builder.build(), captureCallback, handler)
        } catch (_: Exception) { }
    }

    @SuppressLint("MissingPermission")
    fun start(
        preview: Surface? = null,
        width: Int = 1280,
        height: Int = 720,
        onFrame: (AcquiredYuvFrame) -> Unit,
        onAfState: (String) -> Unit = {},
        onStatus: (Boolean, String, String?) -> Unit
    ): Boolean {
        stop()
        val sessionGeneration = generation.incrementAndGet()
        val mgr = camManager ?: run {
            onStatus(false, "CameraManager unavailable", "CameraManager unavailable")
            return false
        }
        if (!hasCameraPermission()) {
            onStatus(false, "Camera permission required", "Grant Camera permission for live Optical Asset Intelligence.")
            return false
        }
        val camId = try {
            mgr.cameraIdList.firstOrNull { id ->
                mgr.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
            } ?: mgr.cameraIdList.firstOrNull()
        } catch (_: Exception) { null }
        if (camId == null) {
            onStatus(false, "No rear camera available", "No rear camera found")
            return false
        }

        try {
            val ch = mgr.getCameraCharacteristics(camId)
            sensorOrientationDeg = ch.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
            activeSensorArray = ch.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
            minFocusDiopters = ch.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f
            val aeRange = ch.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)
            aeRangeLower = aeRange?.lower ?: 0
            aeRangeUpper = aeRange?.upper ?: 0
        } catch (_: Exception) { }

        activeCameraId = camId
        previewSurface = preview
        onFrameCallback = onFrame
        onAfStateCallback = onAfState
        onStatusCallback = onStatus
        framesReceived.set(0L)
        framesDropped.set(0L)
        frameBusy.set(false)
        running.set(true)

        val thread = HandlerThread("AtlasOaiCamera").apply { start() }
        val handler = Handler(thread.looper)
        bgThread = thread
        bgHandler = handler

        val reader = ImageReader.newInstance(width, height, ImageFormat.YUV_420_888, 3)
        imageReader = reader
        reader.setOnImageAvailableListener({ r ->
            if (generation.get() != sessionGeneration) return@setOnImageAvailableListener
            val img = try { r.acquireLatestImage() } catch (_: Exception) { null } ?: return@setOnImageAvailableListener
            framesReceived.incrementAndGet()
            val nowMs = SystemClock.elapsedRealtime()
            val shouldDrop = !running.get() || generation.get() != sessionGeneration ||
                (nowMs - lastAnalyzedMs.get() < minFrameIntervalMs.get()) ||
                !frameBusy.compareAndSet(false, true)
            if (shouldDrop) {
                framesDropped.incrementAndGet()
                try { img.close() } catch (_: Exception) { }
                return@setOnImageAvailableListener
            }
            lastAnalyzedMs.set(nowMs)
            val acquired = try {
                extractYuvAndNv21(img, sensorOrientationDeg)
            } catch (_: Exception) {
                null
            } finally {
                try { img.close() } catch (_: Exception) { }
            }
            if (acquired != null) {
                try {
                    onFrameCallback?.invoke(acquired)
                } finally {
                    frameBusy.set(false)
                }
            } else {
                frameBusy.set(false)
            }
        }, handler)

        OpticalSecurityPolicy.auditSessionStart(camId)
        onStatus(true, "Opening rear camera ($width×$height YUV_420_888, bounded queue=3)…", null)

        return try {
            mgr.openCamera(camId, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    if (!running.get() || generation.get() != sessionGeneration) {
                        try { camera.close() } catch (_: Exception) { }
                        return
                    }
                    cameraDevice = camera
                    openCaptureSession(camera, reader.surface, preview, handler, sessionGeneration)
                }
                override fun onDisconnected(camera: CameraDevice) {
                    if (generation.get() != sessionGeneration) { camera.close(); return }
                    onStatus(false, "Camera disconnected by system", "Camera disconnected")
                    stop()
                }
                override fun onError(camera: CameraDevice, error: Int) {
                    if (generation.get() != sessionGeneration) { camera.close(); return }
                    onStatus(false, "Camera error $error", "Camera2 error code $error")
                    stop()
                }
            }, handler)
            true
        } catch (e: Exception) {
            stop()
            onStatus(false, "Camera open failed", e.message ?: e.javaClass.simpleName)
            false
        }
    }

    private fun openCaptureSession(camera: CameraDevice, readerSurface: Surface, preview: Surface?, handler: Handler,
                                   sessionGeneration: Long) {
        try {
            val outputs = mutableListOf(OutputConfiguration(readerSurface))
            if (preview != null && preview.isValid) outputs += OutputConfiguration(preview)
            val cfg = SessionConfiguration(
                SessionConfiguration.SESSION_REGULAR,
                outputs,
                Executor { task -> handler.post(task) },
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(session: CameraCaptureSession) {
                        if (!running.get() || generation.get() != sessionGeneration) {
                            try { session.close() } catch (_: Exception) { }
                            return
                        }
                        captureSession = session
                        rebuildRepeatingRequest()
                        onStatusCallback?.invoke(true, "Live rear camera active (bounded queue · offline)", null)
                    }
                    override fun onConfigureFailed(session: CameraCaptureSession) {
                        if (generation.get() != sessionGeneration) { session.close(); return }
                        onStatusCallback?.invoke(false, "Camera session config failed", "CameraCaptureSession configuration failed")
                        stop()
                    }
                }
            )
            camera.createCaptureSession(cfg)
        } catch (e: Exception) {
            if (generation.get() == sessionGeneration) {
                onStatusCallback?.invoke(false, "Camera session error", e.message)
                stop()
            }
        }
    }

    private fun createBaseRequestBuilder(camera: CameraDevice, readerSurface: Surface): CaptureRequest.Builder? {
        return try {
            camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                addTarget(readerSurface)
                val p = previewSurface
                if (p != null && p.isValid) addTarget(p)
                if (macroEnabled.get() && minFocusDiopters >= 5.0f) {
                    set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_MACRO)
                } else {
                    set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                }
                set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, exposureComp.get())
                set(
                    CaptureRequest.FLASH_MODE,
                    if (torchEnabled.get()) CaptureRequest.FLASH_MODE_TORCH else CaptureRequest.FLASH_MODE_OFF
                )
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun rebuildRepeatingRequest() {
        val dev = cameraDevice ?: return
        val session = captureSession ?: return
        val reader = imageReader ?: return
        val handler = bgHandler ?: return
        val builder = createBaseRequestBuilder(dev, reader.surface) ?: return
        try {
            session.setRepeatingRequest(builder.build(), captureCallback, handler)
        } catch (_: Exception) { }
    }

    private val captureCallback = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
            val af = when (result.get(CaptureResult.CONTROL_AF_STATE)) {
                CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED -> "FOCUSED_LOCKED"
                CaptureResult.CONTROL_AF_STATE_PASSIVE_FOCUSED -> "PASSIVE_FOCUSED"
                CaptureResult.CONTROL_AF_STATE_PASSIVE_SCAN -> "SCANNING"
                CaptureResult.CONTROL_AF_STATE_ACTIVE_SCAN -> "ACTIVE_SCAN"
                CaptureResult.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED -> "NOT_FOCUSED"
                else -> "INACTIVE"
            }
            if (af != lastAfState) {
                lastAfState = af
                onAfStateCallback?.invoke(af)
            }
        }
    }

    fun stop() {
        generation.incrementAndGet()
        val wasRunning = running.getAndSet(false)
        if (wasRunning) {
            OpticalSecurityPolicy.auditSessionStop(framesReceived.get(), framesDropped.get())
        }
        try { captureSession?.close() } catch (_: Exception) { }
        try { cameraDevice?.close() } catch (_: Exception) { }
        try { imageReader?.close() } catch (_: Exception) { }
        try { bgThread?.quitSafely() } catch (_: Exception) { }
        captureSession = null
        cameraDevice = null
        imageReader = null
        bgThread = null
        bgHandler = null
        previewSurface = null
        frameBusy.set(false)
        lastAfState = "IDLE"
    }

    companion object {
        private fun extractYuvAndNv21(image: android.media.Image, orientationDeg: Int): AcquiredYuvFrame {
            val w = image.width
            val h = image.height
            val yPlane = image.planes[0]
            val uPlane = image.planes[1]
            val vPlane = image.planes[2]

            val ySize = w * h
            val yData = ByteArray(ySize)
            val yBuf = yPlane.buffer
            val yRowStride = yPlane.rowStride
            val yPixStride = yPlane.pixelStride
            if (yPixStride == 1 && yRowStride == w) {
                yBuf.get(yData, 0, minOf(yBuf.remaining(), ySize))
            } else {
                var dst = 0
                for (row in 0 until h) {
                    val base = row * yRowStride
                    for (col in 0 until w) {
                        val idx = base + col * yPixStride
                        yData[dst++] = if (idx in 0 until yBuf.limit()) yBuf.get(idx) else 0
                    }
                }
            }

            // Build NV21 buffer (Y + interleaved VU) for offline ML Kit InputImage.fromByteArray without Bitmap allocation
            val nv21 = ByteArray(ySize + (ySize / 2))
            System.arraycopy(yData, 0, nv21, 0, ySize)
            val vBuf = vPlane.buffer
            val uBuf = uPlane.buffer
            val uvRowStride = vPlane.rowStride
            val uvPixStride = vPlane.pixelStride
            var uvDst = ySize
            val halfH = h / 2
            val halfW = w / 2
            for (row in 0 until halfH) {
                val base = row * uvRowStride
                for (col in 0 until halfW) {
                    val idx = base + col * uvPixStride
                    val vByte = if (idx in 0 until vBuf.limit()) vBuf.get(idx) else 128.toByte()
                    val uByte = if (idx in 0 until uBuf.limit()) uBuf.get(idx) else 128.toByte()
                    if (uvDst + 1 < nv21.size) {
                        nv21[uvDst++] = vByte
                        nv21[uvDst++] = uByte
                    }
                }
            }

            return AcquiredYuvFrame(
                width = w,
                height = h,
                sensorOrientationDeg = orientationDeg,
                timestampNanos = image.timestamp,
                receivedElapsedNanos = SystemClock.elapsedRealtimeNanos(),
                yPlane = yData,
                nv21 = nv21
            )
        }
    }
}
