package dev.paulinotech.atlas.acquisition.optical

import dev.paulinotech.atlas.acquisition.optical.model.ExtractedIdentifier
import dev.paulinotech.atlas.acquisition.optical.model.NormalizedBoundingBox
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer

/**
 * Pure-Java offline barcode & 2D symbology recognizer (QR, Data Matrix, Code 128, Code 39,
 * EAN-13, EAN-8, UPC-A, PDF417, Aztec) running directly on the Camera2 Y-luma plane with ROI support.
 */
class AssetBarcodeRecognizer {
    private val reader = MultiFormatReader().apply {
        setHints(
            mapOf(
                DecodeHintType.POSSIBLE_FORMATS to listOf(
                    BarcodeFormat.QR_CODE,
                    BarcodeFormat.DATA_MATRIX,
                    BarcodeFormat.CODE_128,
                    BarcodeFormat.CODE_39,
                    BarcodeFormat.EAN_13,
                    BarcodeFormat.EAN_8,
                    BarcodeFormat.UPC_A,
                    BarcodeFormat.PDF_417,
                    BarcodeFormat.AZTEC
                ),
                DecodeHintType.TRY_HARDER to true
            )
        )
    }

    @Synchronized
    fun decodeYPlane(
        yPlane: ByteArray,
        width: Int,
        height: Int,
        roi: NormalizedBoundingBox = NormalizedBoundingBox(0f, 0f, 1f, 1f)
    ): List<ExtractedIdentifier> {
        if (width < 16 || height < 16 || yPlane.size < width * height) return emptyList()
        val left = (roi.left.coerceIn(0f, 0.85f) * width).toInt()
        val top = (roi.top.coerceIn(0f, 0.85f) * height).toInt()
        val cropW = ((roi.right.coerceIn(0.15f, 1f) * width).toInt() - left).coerceIn(16, width - left)
        val cropH = ((roi.bottom.coerceIn(0.15f, 1f) * height).toInt() - top).coerceIn(16, height - top)

        return try {
            val src = PlanarYUVLuminanceSource(yPlane, width, height, left, top, cropW, cropH, false)
            val bitmap = BinaryBitmap(HybridBinarizer(src))
            val result = reader.decodeWithState(bitmap)
            val pts = result.resultPoints
            val box = if (pts != null && pts.isNotEmpty()) {
                val xs = pts.mapNotNull { it?.x }
                val ys = pts.mapNotNull { it?.y }
                if (xs.isNotEmpty() && ys.isNotEmpty()) {
                    NormalizedBoundingBox(
                        left = ((left + xs.min()) / width.toFloat()).coerceIn(0f, 1f),
                        top = ((top + ys.min()) / height.toFloat()).coerceIn(0f, 1f),
                        right = ((left + xs.max()) / width.toFloat()).coerceIn(0f, 1f),
                        bottom = ((top + ys.max()) / height.toFloat()).coerceIn(0f, 1f)
                    )
                } else roi
            } else roi
            AssetIdentifierParser.parseBarcodePayload(result.text.orEmpty(), result.barcodeFormat.name, box)
        } catch (_: Exception) {
            emptyList()
        } finally {
            reader.reset()
        }
    }
}
