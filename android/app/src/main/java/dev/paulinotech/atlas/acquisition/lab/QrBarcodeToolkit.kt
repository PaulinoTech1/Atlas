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
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeWriter
import java.util.concurrent.Executors

@Immutable
data class ParsedQrPayload(
    val kind: String,
    val title: String,
    val summary: String,
    val rawText: String,
    val format: String = "QR_CODE",
    val containsSecret: Boolean = false
)

@Immutable
data class QrMatrix(val size: Int, val bits: List<Boolean>)

@Immutable
data class QrToolkitUiState(
    val scanning: Boolean = false,
    val status: String = "QR / Barcode scanner idle (RAM-only rear camera, zero saved photos)",
    val lastScan: ParsedQrPayload? = null,
    val revealSecret: Boolean = false,
    val scanHistory: List<ParsedQrPayload> = emptyList(),
    val genInput: String = "https://atlas.local/pixel",
    val genMatrix: QrMatrix? = null,
    val nfcBridgeNotice: String? = null,
    val error: String? = null
)

/**
 * Pixel RAM-only QR & Barcode Scanner + Generator + 1-tap QR-to-NFC HCE Vault Bridge.
 * Uses pure-Java ZXing Core + Camera2 YUV_420_888 luma plane directly (zero saved photos, zero Play bloat).
 */
class QrBarcodeToolkit(context: Context) {
    private val app = context.applicationContext
    private val camManager = app.getSystemService(CameraManager::class.java)
    private var bgThread: HandlerThread? = null
    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var imageReader: ImageReader? = null
    private var lastDecodeMs = 0L
    private var lastRaw = ""
    private val reader = MultiFormatReader().apply {
        setHints(
            mapOf(
                DecodeHintType.POSSIBLE_FORMATS to listOf(
                    BarcodeFormat.QR_CODE,
                    BarcodeFormat.CODE_128,
                    BarcodeFormat.CODE_39,
                    BarcodeFormat.EAN_13,
                    BarcodeFormat.EAN_8,
                    BarcodeFormat.UPC_A,
                    BarcodeFormat.DATA_MATRIX,
                    BarcodeFormat.PDF_417,
                    BarcodeFormat.AZTEC
                ),
                DecodeHintType.TRY_HARDER to true
            )
        )
    }

    fun hasCameraPermission(): Boolean =
        ContextCompat.checkSelfPermission(app, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    fun startScan(onScan: (ParsedQrPayload) -> Unit, onStatus: (Boolean, String, String?) -> Unit): Boolean {
        stopScan()
        val mgr = camManager ?: run {
            onStatus(false, "CameraManager unavailable", "CameraManager unavailable")
            return false
        }
        if (!hasCameraPermission()) {
            onStatus(false, "Camera permission required", "Grant Camera permission to scan QR & barcodes (RAM-only).")
            return false
        }
        val camId = try {
            mgr.cameraIdList.firstOrNull { id ->
                mgr.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
            } ?: mgr.cameraIdList.firstOrNull()
        } catch (_: Exception) { null }

        if (camId == null) {
            onStatus(false, "No rear camera found", "No rear camera found")
            return false
        }

        lastRaw = ""
        onStatus(true, "Scanning QR / Barcodes with rear camera (point at any QR, Wi-Fi QR, or barcode)…", null)
        val thread = HandlerThread("AtlasQrCam").apply { start() }
        val handler = Handler(thread.looper)
        bgThread = thread

        val imgReader = ImageReader.newInstance(640, 480, ImageFormat.YUV_420_888, 2)
        imageReader = imgReader
        imgReader.setOnImageAvailableListener({ r ->
            val img = try { r.acquireLatestImage() } catch (_: Exception) { null } ?: return@setOnImageAvailableListener
            try {
                val now = System.currentTimeMillis()
                if (now - lastDecodeMs >= 160L) {
                    lastDecodeMs = now
                    decodeYPlane(img)?.let { parsed ->
                        if (parsed.rawText != lastRaw) {
                            lastRaw = parsed.rawText
                            onScan(parsed)
                        }
                    }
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
                        val surface = imgReader.surface
                        val req = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                            addTarget(surface)
                            set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                            set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                        }.build()
                        val cfg = SessionConfiguration(
                            SessionConfiguration.SESSION_REGULAR,
                            listOf(OutputConfiguration(surface)),
                            Executors.newSingleThreadExecutor(),
                            object : CameraCaptureSession.StateCallback() {
                                override fun onConfigured(session: CameraCaptureSession) {
                                    captureSession = session
                                    try { session.setRepeatingRequest(req, null, handler) } catch (e: Exception) {
                                        onStatus(false, "QR scanner stopped", e.message)
                                    }
                                }
                                override fun onConfigureFailed(session: CameraCaptureSession) {
                                    onStatus(false, "QR scanner failed", "Camera session config failed")
                                }
                            }
                        )
                        camera.createCaptureSession(cfg)
                    } catch (e: Exception) {
                        onStatus(false, "QR scanner error", e.message)
                        stopScan()
                    }
                }
                override fun onDisconnected(camera: CameraDevice) { stopScan() }
                override fun onError(camera: CameraDevice, error: Int) {
                    stopScan()
                    onStatus(false, "Camera error $error", "Camera error code $error")
                }
            }, handler)
            true
        } catch (err: Exception) {
            stopScan()
            onStatus(false, "QR scanner failed", err.message ?: err.javaClass.simpleName)
            false
        }
    }

    private fun decodeYPlane(image: Image): ParsedQrPayload? {
        val w = image.width
        val h = image.height
        val yPlane = image.planes[0]
        val buf = yPlane.buffer
        val rowStride = yPlane.rowStride
        val pixStride = yPlane.pixelStride
        val yData = ByteArray(w * h)
        if (pixStride == 1 && rowStride == w) {
            buf.get(yData, 0, minOf(buf.remaining(), yData.size))
        } else {
            var dst = 0
            for (row in 0 until h) {
                val base = row * rowStride
                for (col in 0 until w) {
                    val idx = base + col * pixStride
                    yData[dst++] = if (idx in 0 until buf.limit()) buf.get(idx) else 0
                }
            }
        }
        return try {
            val src = PlanarYUVLuminanceSource(yData, w, h, 0, 0, w, h, false)
            val bitmap = BinaryBitmap(HybridBinarizer(src))
            val res = reader.decodeWithState(bitmap)
            parsePayload(res.text, res.barcodeFormat.name)
        } catch (_: Exception) {
            null
        } finally {
            reader.reset()
        }
    }

    fun stopScan() {
        try { captureSession?.close() } catch (_: Exception) {}
        try { cameraDevice?.close() } catch (_: Exception) {}
        try { imageReader?.close() } catch (_: Exception) {}
        try { bgThread?.quitSafely() } catch (_: Exception) {}
        captureSession = null
        cameraDevice = null
        imageReader = null
        bgThread = null
    }

    companion object {
        fun generateQr(text: String): QrMatrix? {
            if (text.isBlank()) return null
            return try {
                val bitMatrix = QRCodeWriter().encode(text.take(512), BarcodeFormat.QR_CODE, 0, 0)
                val sz = bitMatrix.width
                val bits = ArrayList<Boolean>(sz * sz)
                for (y in 0 until sz) {
                    for (x in 0 until sz) {
                        bits += bitMatrix.get(x, y)
                    }
                }
                QrMatrix(sz, bits)
            } catch (_: Exception) {
                null
            }
        }

        private val SECRET_QUERY_REGEX = Regex(
            """([?&](?:secret|password|passwd|pwd|pass|token|access_token|api_key|apikey|private_key|key)=)([^&#\s]+)""",
            RegexOption.IGNORE_CASE
        )
        private val URL_USERINFO_PASS_REGEX = Regex("""(https?://[^/\s:@]+:)([^/\s@]+)(@)""", RegexOption.IGNORE_CASE)

        fun parsePayload(raw: String, format: String = "QR_CODE"): ParsedQrPayload {
            val trimmed = raw.trim()
            if (trimmed.startsWith("WIFI:", ignoreCase = true)) {
                val ssid = Regex("S:([^;]*)").find(trimmed)?.groupValues?.get(1).orEmpty()
                val type = Regex("T:([^;]*)").find(trimmed)?.groupValues?.get(1).orEmpty().ifEmpty { "OPEN" }
                val pass = Regex("P:([^;]*)").find(trimmed)?.groupValues?.get(1).orEmpty()
                val hasSecret = pass.isNotEmpty()
                val summary = if (hasSecret) {
                    "Auth: $type · Pass: •••••••• (masked — tap Reveal to view)"
                } else {
                    "Auth: $type (open network)"
                }
                return ParsedQrPayload(
                    kind = "Wi-Fi Credentials",
                    title = "Wi-Fi: $ssid",
                    summary = summary,
                    rawText = trimmed,
                    format = format,
                    containsSecret = hasSecret
                )
            }
            if (trimmed.startsWith("otpauth://", true)) {
                val afterScheme = trimmed.substringAfter("://")
                val otpType = afterScheme.substringBefore("/").uppercase().ifBlank { "OTP" }
                val labelRaw = afterScheme.substringAfter("/", "").substringBefore("?").ifBlank { "Authenticator Account" }
                val issuer = Regex("""[?&]issuer=([^&#\s]+)""", RegexOption.IGNORE_CASE)
                    .find(trimmed)?.groupValues?.get(1)?.take(32)
                val title = if (!issuer.isNullOrBlank()) "$issuer ($otpType)" else "Authenticator ($otpType)"
                return ParsedQrPayload(
                    kind = "2FA TOTP / OTP",
                    title = title,
                    summary = "Account: ${labelRaw.take(48)} · Seed: •••••••• (masked — tap Reveal or Import to Titan M2)",
                    rawText = trimmed,
                    format = format,
                    containsSecret = true
                )
            }
            if (trimmed.startsWith("http://", true) || trimmed.startsWith("https://", true)) {
                val hasSecret = SECRET_QUERY_REGEX.containsMatchIn(trimmed) || URL_USERINFO_PASS_REGEX.containsMatchIn(trimmed)
                val masked = if (hasSecret) {
                    URL_USERINFO_PASS_REGEX.replace(
                        SECRET_QUERY_REGEX.replace(trimmed) { "${it.groupValues[1]}••••" }
                    ) { "${it.groupValues[1]}••••${it.groupValues[3]}" }
                } else trimmed
                val host = masked.substringAfter("://").substringBefore("/").substringAfterLast("@")
                return ParsedQrPayload(
                    kind = if (hasSecret) "Web URL (Contains Secret)" else "Web URL",
                    title = host.ifBlank { "URL" },
                    summary = masked.take(140),
                    rawText = trimmed,
                    format = format,
                    containsSecret = hasSecret
                )
            }
            if (trimmed.startsWith("BEGIN:VCARD", true)) {
                val fn = Regex("FN:([^\r\n]*)").find(trimmed)?.groupValues?.get(1) ?: "Contact Card"
                return ParsedQrPayload("vCard Contact", fn, trimmed.lines().take(3).joinToString(" · "), trimmed, format)
            }
            if (trimmed.startsWith("MATMSG:", true) || trimmed.startsWith("mailto:", true)) {
                return ParsedQrPayload("Email URI", "Email Link", trimmed, trimmed, format)
            }
            val looksSecret = SECRET_QUERY_REGEX.containsMatchIn(trimmed)
            val safeSummary = if (looksSecret) {
                SECRET_QUERY_REGEX.replace(trimmed) { "${it.groupValues[1]}••••" }.take(140)
            } else trimmed.take(140)
            return ParsedQrPayload(
                if (format == "QR_CODE") "Text / Data" else "Barcode ($format)",
                if (looksSecret) "Sensitive Text" else trimmed.take(32),
                safeSummary,
                trimmed,
                format,
                containsSecret = looksSecret
            )
        }
    }
}
