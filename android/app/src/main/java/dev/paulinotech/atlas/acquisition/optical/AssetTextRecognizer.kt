package dev.paulinotech.atlas.acquisition.optical

import dev.paulinotech.atlas.acquisition.optical.model.ExtractedIdentifier
import dev.paulinotech.atlas.acquisition.optical.model.IdentifierSource
import dev.paulinotech.atlas.acquisition.optical.model.NormalizedBoundingBox
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

data class OcrRecognitionResult(
    val fullText: String,
    val lineCount: Int,
    val meanConfidence: Float,
    val identifiers: List<ExtractedIdentifier>,
    val latencyMs: Float,
    val error: String? = null
)

/**
 * Bundled, 100% offline on-device Latin OCR recognizer backed by ML Kit Text Recognition.
 * Zero cloud calls, zero raw frame persistence, bounded synchronous await with timeout.
 */
class AssetTextRecognizer {
    @Volatile
    private var client: TextRecognizer? = null

    private fun ensureClient(): TextRecognizer {
        client?.let { return it }
        synchronized(this) {
            client?.let { return it }
            val created = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
            client = created
            return created
        }
    }

    fun recognizeNv21(
        nv21: ByteArray,
        width: Int,
        height: Int,
        rotationDeg: Int,
        timeoutMs: Long = 650L
    ): OcrRecognitionResult {
        val t0 = System.nanoTime()
        return try {
            val image = InputImage.fromByteArray(
                nv21,
                width,
                height,
                rotationDeg,
                InputImage.IMAGE_FORMAT_NV21
            )
            val latch = CountDownLatch(1)
            val resultRef = AtomicReference<Text?>(null)
            val errRef = AtomicReference<Exception?>(null)

            ensureClient().process(image)
                .addOnSuccessListener { txt ->
                    resultRef.set(txt)
                    latch.countDown()
                }
                .addOnFailureListener { exc ->
                    errRef.set(exc)
                    latch.countDown()
                }

            val completed = latch.await(timeoutMs, TimeUnit.MILLISECONDS)
            val latencyMs = (System.nanoTime() - t0) / 1_000_000f
            if (!completed) {
                return OcrRecognitionResult("", 0, 0f, emptyList(), latencyMs, "OCR timeout (${timeoutMs} ms)")
            }
            errRef.get()?.let { exc ->
                return OcrRecognitionResult("", 0, 0f, emptyList(), latencyMs, exc.message ?: exc.javaClass.simpleName)
            }
            val text = resultRef.get() ?: return OcrRecognitionResult("", 0, 0f, emptyList(), latencyMs)

            val allLines = mutableListOf<String>()
            val lineConfs = mutableListOf<Float>()
            val extracted = mutableListOf<ExtractedIdentifier>()
            val imgW = if (rotationDeg == 90 || rotationDeg == 270) height.toFloat() else width.toFloat()
            val imgH = if (rotationDeg == 90 || rotationDeg == 270) width.toFloat() else height.toFloat()

            for (block in text.textBlocks) {
                for (line in block.lines) {
                    val sanitized = OpticalSecurityPolicy.sanitizeUntrustedText(line.text, maxLen = 160)
                    if (sanitized.isBlank()) continue
                    allLines += sanitized
                    val conf = try {
                        line.confidence.takeIf { it.isFinite() && it > 0f } ?: 0.72f
                    } catch (_: Throwable) { 0.72f }
                    lineConfs += conf
                    val box = line.boundingBox?.let { r ->
                        NormalizedBoundingBox(
                            left = (r.left / imgW).coerceIn(0f, 1f),
                            top = (r.top / imgH).coerceIn(0f, 1f),
                            right = (r.right / imgW).coerceIn(0f, 1f),
                            bottom = (r.bottom / imgH).coerceIn(0f, 1f)
                        )
                    }
                    extracted += AssetIdentifierParser.parseOcrText(sanitized, conf, IdentifierSource.OCR, box)
                }
            }

            val joined = allLines.joinToString("\n")
            val meanConf = if (lineConfs.isNotEmpty()) lineConfs.average().toFloat() else 0f
            // Also parse across joined multi-line label text (e.g., "S/N\nABC123456")
            if (joined.isNotBlank()) {
                extracted += AssetIdentifierParser.parseOcrText(joined, meanConf.coerceAtLeast(0.55f), IdentifierSource.OCR, null)
            }
            val deduped = extracted
                .groupBy { it.kind to it.normalizedValue }
                .values
                .map { group -> group.maxBy { it.validationConfidence } }

            OcrRecognitionResult(
                fullText = joined,
                lineCount = allLines.size,
                meanConfidence = meanConf,
                identifiers = deduped,
                latencyMs = latencyMs
            )
        } catch (e: Throwable) {
            val latencyMs = (System.nanoTime() - t0) / 1_000_000f
            OcrRecognitionResult("", 0, 0f, emptyList(), latencyMs, e.message ?: e.javaClass.simpleName)
        }
    }

    fun close() {
        synchronized(this) {
            try { client?.close() } catch (_: Exception) { }
            client = null
        }
    }
}
