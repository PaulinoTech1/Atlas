package dev.paulinotech.atlas.acquisition.bluetooth

import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** Session-local evidence about the phone orientation at receipt, plus circular RF power-lobe direction estimation. */
object BleSignalAnalysis {
    data class Sector(val azimuthBin: Int, val elevationBin: Int, val count: Int,
                      val medianDbm: Int, val spreadDb: Int, val x: Float, val y: Float, val z: Float)

    data class DirectionalEstimate(
        val peakAzimuthDeg: Int,
        val cardinal: String,
        val peakDbm: Int,
        val nullDbm: Int,
        val swingDb: Int,
        val sweptSectors: Int,
        val dirX: Float,
        val dirY: Float,
        val dirZ: Float,
        val confident: Boolean,
        val guidance: String
    )

    data class Summary(val sessionSamples: Int, val targetSamples: Int, val pairedSamples: Int,
                       val missingRssi: Int, val missingOrientation: Int, val missingSourceTime: Int,
                       val sequenceGapsAtLeast: Long, val sectors: List<Sector>) {
        val comparableSectors: List<Sector> get() = sectors.filter { it.count >= 3 && it.spreadDb <= 8 }
        val repeatableCoverage: Boolean get() = comparableSectors.map { it.azimuthBin / 3 }.distinct().size == 4
    }

    fun summarize(history: List<BleObservation>, address: String?): Summary {
        val session = history.firstOrNull()?.orientationSessionId
        val current = if (session == null) emptyList() else history.filter { it.orientationSessionId == session }
        val target = if (address == null) emptyList() else current.filter { it.address == address }
        val gaps = current.mapNotNull { it.scanSequence }.sorted().zipWithNext()
            .sumOf { (first, next) -> (next - first - 1).coerceAtLeast(0) }
        val groups = target.asSequence().filter { it.rssiDbm != null && it.phoneOrientation != null }
            .mapNotNull { event ->
                val orientation = event.phoneOrientation!!
                val length = sqrt(orientation.x * orientation.x + orientation.y * orientation.y + orientation.z * orientation.z)
                if (!length.isFinite() || length < 0.5f) return@mapNotNull null
                val x = orientation.x / length
                val y = orientation.y / length
                val z = orientation.z / length
                val azimuth = Math.toDegrees(atan2(z.toDouble(), x.toDouble())).toInt()
                val elevation = Math.toDegrees(asin(y.coerceIn(-1f, 1f).toDouble())).toInt()
                Triple(((azimuth + 180) % 360) / 30 to (elevation + 90) / 30, event.rssiDbm!!, floatArrayOf(x, y, z))
            }.groupBy { it.first }
        val sectors = groups.map { (key, values) ->
            val median = median(values.map { it.second })
            val spread = median(values.map { kotlin.math.abs(it.second - median) })
            val x = values.map { it.third[0] }.average().toFloat()
            val y = values.map { it.third[1] }.average().toFloat()
            val z = values.map { it.third[2] }.average().toFloat()
            Sector(key.first, key.second, values.size, median, spread, x, y, z)
        }.sortedWith(compareByDescending<Sector> { it.count }.thenBy { it.azimuthBin }.thenBy { it.elevationBin })
        return Summary(current.size, target.size, target.count { it.rssiDbm != null && it.phoneOrientation != null },
            target.count { it.rssiDbm == null }, target.count { it.phoneOrientation == null },
            target.count { it.sourceElapsedNanos == null }, gaps, sectors)
    }

    /**
     * Estimates the strongest RF signal compass bearing using per-sector median RSSI (rejects multipath outliers)
     * and linear RF power weighting (10^((dBm - min)/10)) in our compass-anchored Y-Up frame (X=East, Y=Up, Z=North).
     */
    fun estimateDirection(summary: Summary): DirectionalEstimate? {
        // Collapse elevation bands into 12 horizontal azimuth sectors (30 deg each), using the strongest median per azimuth
        val byAzimuth = summary.sectors
            .filter { it.count >= 2 }
            .groupBy { it.azimuthBin }
            .mapValues { (_, list) -> list.maxBy { it.medianDbm } }
            .values.toList()
        if (byAzimuth.isEmpty()) return null

        val minDbm = byAzimuth.minOf { it.medianDbm }
        val maxSector = byAzimuth.maxBy { it.medianDbm }
        val swing = maxSector.medianDbm - minDbm

        var wx = 0.0; var wy = 0.0; var wz = 0.0; var wSum = 0.0
        for (s in byAzimuth) {
            val weight = 10.0.pow(((s.medianDbm - minDbm).coerceIn(0, 30)) / 10.0) * minOf(s.count, 8)
            wx += s.x * weight
            wy += s.y * weight
            wz += s.z * weight
            wSum += weight
        }
        val len = sqrt(wx * wx + wy * wy + wz * wz).coerceAtLeast(1e-6)
        val dx = (wx / len).toFloat()
        val dy = (wy / len).toFloat()
        val dz = (wz / len).toFloat()

        // Compass bearing: 0 deg = North (+Z), 90 deg = East (+X), 180 deg = South (-Z), 270 deg = West (-X)
        val rawDeg = Math.toDegrees(atan2(dx.toDouble(), dz.toDouble()))
        val deg = (((rawDeg % 360.0) + 360.0) % 360.0).roundToInt() % 360
        val cardinals = arrayOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")
        val cardinal = cardinals[((deg + 22.5) / 45.0).toInt() % 8]
        val swept = byAzimuth.size
        val confident = swept >= 4 && swing >= 4

        val guidance = when {
            swept < 4 -> "Turn slowly through 360° holding phone near chest ($swept/12 azimuth sectors swept)"
            swing < 4 -> "Signal nearly uniform (+${swing} dB swing across $swept sectors) — hold phone closer to torso for body-shadowing contrast"
            else -> "Peak signal lobe: $deg° $cardinal (${maxSector.medianDbm} dBm vs $minDbm dBm null · +${swing} dB front-to-back swing)"
        }
        return DirectionalEstimate(deg, cardinal, maxSector.medianDbm, minDbm, swing, swept, dx, dy, dz, confident, guidance)
    }

    private fun median(values: List<Int>): Int {
        val sorted = values.sorted()
        return if (sorted.size % 2 == 1) sorted[sorted.size / 2]
            else ((sorted[sorted.size / 2 - 1] + sorted[sorted.size / 2]) / 2.0).roundToInt()
    }
}
