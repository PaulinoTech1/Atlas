package dev.paulinotech.atlas.acquisition.optical

import dev.paulinotech.atlas.acquisition.optical.model.FrameQualityMetrics
import dev.paulinotech.atlas.acquisition.optical.model.NormalizedBoundingBox
import kotlin.math.sqrt

/**
 * Pure-Kotlin bounded optical frame quality assessment, ROI extraction, perspective-quad rectification,
 * and rolling latency percentile tracker (P50 / P95 / P99).
 *
 * Operates directly on the Camera2 Y-luma plane to minimize heap allocations and memory copies.
 */
object OpticalFramePipeline {

    /**
     * Evaluates image luminance, contrast, and Laplacian-variance sharpness on the Y-plane
     * (optionally restricted to an ROI box) using strided sampling for sub-millisecond execution.
     */
    fun assessYPlaneQuality(
        yPlane: ByteArray,
        width: Int,
        height: Int,
        roi: NormalizedBoundingBox = NormalizedBoundingBox(0.10f, 0.15f, 0.90f, 0.85f)
    ): FrameQualityMetrics {
        if (width < 8 || height < 8 || yPlane.size < width * height) {
            return FrameQualityMetrics(qualityNote = "Invalid or empty Y-plane")
        }
        val x0 = (roi.left.coerceIn(0f, 0.9f) * width).toInt().coerceIn(1, width - 2)
        val x1 = (roi.right.coerceIn(0.1f, 1f) * width).toInt().coerceIn(x0 + 1, width - 1)
        val y0 = (roi.top.coerceIn(0f, 0.9f) * height).toInt().coerceIn(1, height - 2)
        val y1 = (roi.bottom.coerceIn(0.1f, 1f) * height).toInt().coerceIn(y0 + 1, height - 1)

        val stepX = ((x1 - x0) / 80).coerceAtLeast(1)
        val stepY = ((y1 - y0) / 60).coerceAtLeast(1)

        var sumLuma = 0.0
        var sumLumaSq = 0.0
        var sumLap = 0.0
        var sumLapSq = 0.0
        var count = 0

        var y = y0
        while (y < y1) {
            val row = y * width
            val rowUp = (y - 1) * width
            val rowDn = (y + 1) * width
            var x = x0
            while (x < x1) {
                val c = yPlane[row + x].toInt() and 0xFF
                val u = yPlane[rowUp + x].toInt() and 0xFF
                val d = yPlane[rowDn + x].toInt() and 0xFF
                val l = yPlane[row + x - 1].toInt() and 0xFF
                val r = yPlane[row + x + 1].toInt() and 0xFF
                val lap = (4 * c - u - d - l - r).toDouble()
                sumLuma += c
                sumLumaSq += c * c
                sumLap += lap
                sumLapSq += lap * lap
                count++
                x += stepX
            }
            y += stepY
        }

        if (count == 0) return FrameQualityMetrics(qualityNote = "Empty ROI")

        val mean = sumLuma / count
        val variance = (sumLumaSq / count - mean * mean).coerceAtLeast(0.0)
        val contrast = sqrt(variance)
        val lapMean = sumLap / count
        val lapVar = (sumLapSq / count - lapMean * lapMean).coerceAtLeast(0.0)

        val lowLight = mean < 42.0
        val overexposed = mean > 225.0
        val motionBlur = lapVar < 85.0
        val sharpScore = (lapVar / 350.0).coerceIn(0.0, 1.0)
        val contrastScore = (contrast / 55.0).coerceIn(0.0, 1.0)
        val exposureScore = when {
            lowLight -> (mean / 42.0).coerceIn(0.0, 1.0)
            overexposed -> ((255.0 - mean) / 30.0).coerceIn(0.0, 1.0)
            else -> 1.0
        }
        val composite = (sharpScore * 0.50 + contrastScore * 0.25 + exposureScore * 0.25).toFloat().coerceIn(0f, 1f)
        val usable = !motionBlur && !lowLight && !overexposed && contrast >= 14.0

        val note = when {
            lowLight -> "Low light (luma ${mean.toInt()}) — enable Torch or move closer"
            overexposed -> "Glare / overexposed (luma ${mean.toInt()}) — tilt to avoid label reflection"
            motionBlur -> "Motion blur / out of focus (sharpness ${lapVar.toInt()}) — hold steady or tap-to-focus"
            contrast < 14.0 -> "Low label contrast — adjust viewing angle"
            else -> "Good optical quality (sharpness ${lapVar.toInt()} · contrast ${contrast.toInt()})"
        }

        return FrameQualityMetrics(
            lumaMean = mean.toFloat(),
            contrastStd = contrast.toFloat(),
            laplacianSharpness = lapVar.toFloat(),
            motionBlurDetected = motionBlur,
            lowLightDetected = lowLight,
            overexposedDetected = overexposed,
            qualityScore = composite,
            usableForOcr = usable,
            qualityNote = note
        )
    }

    /**
     * Pure-Kotlin bilinear perspective quad rectification on the Y-luma plane for oblique equipment labels.
     * Maps normalized 4-corner quad (TL, TR, BR, BL) to a flat [outWidth] × [outHeight] grayscale image.
     */
    fun rectifyPerspectiveQuad(
        yPlane: ByteArray,
        srcWidth: Int,
        srcHeight: Int,
        topLeft: Pair<Float, Float>,
        topRight: Pair<Float, Float>,
        bottomRight: Pair<Float, Float>,
        bottomLeft: Pair<Float, Float>,
        outWidth: Int,
        outHeight: Int
    ): ByteArray {
        val dst = ByteArray(outWidth * outHeight)
        if (srcWidth <= 1 || srcHeight <= 1 || yPlane.size < srcWidth * srcHeight) return dst
        val maxX = (srcWidth - 1).toFloat()
        val maxY = (srcHeight - 1).toFloat()
        for (oy in 0 until outHeight) {
            val v = oy.toFloat() / (outHeight - 1).coerceAtLeast(1)
            val lx = topLeft.first + (bottomLeft.first - topLeft.first) * v
            val ly = topLeft.second + (bottomLeft.second - topLeft.second) * v
            val rx = topRight.first + (bottomRight.first - topRight.first) * v
            val ry = topRight.second + (bottomRight.second - topRight.second) * v
            val rowOff = oy * outWidth
            for (ox in 0 until outWidth) {
                val u = ox.toFloat() / (outWidth - 1).coerceAtLeast(1)
                val sx = ((lx + (rx - lx) * u).coerceIn(0f, 1f) * maxX)
                val sy = ((ly + (ry - ly) * u).coerceIn(0f, 1f) * maxY)
                val ix = sx.toInt().coerceIn(0, srcWidth - 2)
                val iy = sy.toInt().coerceIn(0, srcHeight - 2)
                val fx = sx - ix
                val fy = sy - iy
                val p00 = yPlane[iy * srcWidth + ix].toInt() and 0xFF
                val p10 = yPlane[iy * srcWidth + ix + 1].toInt() and 0xFF
                val p01 = yPlane[(iy + 1) * srcWidth + ix].toInt() and 0xFF
                val p11 = yPlane[(iy + 1) * srcWidth + ix + 1].toInt() and 0xFF
                val top = p00 + (p10 - p00) * fx
                val bot = p01 + (p11 - p01) * fx
                dst[rowOff + ox] = (top + (bot - top) * fy).toInt().coerceIn(0, 255).toByte()
            }
        }
        return dst
    }

    /** Bounded rolling latency tracker (ring buffer of 128 samples -> zero unbounded memory growth). */
    class RollingLatencyStats(private val capacity: Int = 128) {
        private val samples = FloatArray(capacity)
        private var count = 0
        private var cursor = 0

        @Synchronized
        fun record(ms: Float) {
            if (!ms.isFinite() || ms < 0f) return
            samples[cursor] = ms
            cursor = (cursor + 1) % capacity
            if (count < capacity) count++
        }

        @Synchronized
        fun reset() {
            count = 0
            cursor = 0
        }

        @Synchronized
        fun percentiles(): Triple<Float, Float, Float> {
            if (count == 0) return Triple(0f, 0f, 0f)
            val copy = samples.copyOfRange(0, count)
            copy.sort()
            fun pct(p: Float): Float {
                val idx = ((copy.size - 1) * p).toInt().coerceIn(0, copy.size - 1)
                return copy[idx]
            }
            return Triple(pct(0.50f), pct(0.95f), pct(0.99f))
        }
    }
}
