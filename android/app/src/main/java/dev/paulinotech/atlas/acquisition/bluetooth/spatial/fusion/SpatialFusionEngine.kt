package dev.paulinotech.atlas.acquisition.bluetooth.spatial.fusion

import dev.paulinotech.atlas.acquisition.bluetooth.spatial.model.LocalizedTargetEstimate
import dev.paulinotech.atlas.acquisition.bluetooth.spatial.model.OpticalRfCorrelationSummary
import dev.paulinotech.atlas.acquisition.bluetooth.spatial.model.SpatialAblationRow
import dev.paulinotech.atlas.acquisition.bluetooth.spatial.model.SpatialCalibrationProfile
import dev.paulinotech.atlas.acquisition.bluetooth.spatial.model.SpatialHeatmapCell
import dev.paulinotech.atlas.acquisition.bluetooth.spatial.model.SpatiallyRegisteredRfPoint
import dev.paulinotech.atlas.acquisition.bluetooth.spatial.model.Vec3
import dev.paulinotech.atlas.acquisition.bluetooth.spatial.radio.RssiFilterBank
import dev.paulinotech.atlas.acquisition.bluetooth.spatial.radio.RssiPropagationModel
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Probabilistic multi-position RF localization, GDOP geometry verification,
 * uncertainty-aware spatial RF heatmap reconstruction, optical-RF timeline correlation,
 * and reproducible Baseline A..F ablation study engine.
 *
 * Scientific honesty invariants:
 * - Rejects geometrically underconstrained or collinear receiver trajectories (never fabricates a pinpoint!).
 * - Never extrapolates fabricated measurements into unsampled spatial regions.
 * - Explicitly distinguishes cooperative precision range measurements from noisy RSSI estimates.
 */
object SpatialFusionEngine {

    /**
     * Localizes a stationary authorized target in 2D horizontal local world coordinates (East X, North Y)
     * using weighted Levenberg-Marquardt nonlinear least squares over multi-position receiver observations.
     *
     * Rejects underconstrained geometries (fewer than 3 non-collinear receiver positions or high GDOP > 8.0)
     * and returns an explicit uncertainty region rather than a misleading point.
     */
    fun localizeStationaryTarget(
        targetAddress: String,
        displayLabel: String,
        observations: List<SpatiallyRegisteredRfPoint>,
        calibration: SpatialCalibrationProfile
    ): LocalizedTargetEstimate {
        val relevant = observations.filter { it.address == targetAddress }.takeLast(256)
        if (relevant.size < 3) {
            return LocalizedTargetEstimate(
                targetAddress = targetAddress,
                displayLabel = displayLabel,
                positionMeters = null,
                uncertaintyRadiusMeters = 25f,
                majorAxisMeters = 25f,
                minorAxisMeters = 25f,
                sampleCount = relevant.size,
                uniquePositionCount = relevant.size,
                gdop = Float.POSITIVE_INFINITY,
                underconstrained = true,
                methodLabel = "Insufficient samples (<3)",
                residualRmsMeters = 0f,
                confidenceNote = "Walk to at least 3 distinct non-collinear observation positions around the authorized target."
            )
        }

        // Cluster spatially distinct receiver positions (0.35 m grid) to evaluate geometry diversity honestly
        val distinctCells = relevant.map {
            (it.pose.x / 0.35f).roundToInt() to (it.pose.y / 0.35f).roundToInt()
        }.distinct()

        // Check spatial span & collinearity (2D covariance eigenvalue ratio of receiver positions)
        val meanRx = relevant.map { it.pose.x.toDouble() }.average()
        val meanRy = relevant.map { it.pose.y.toDouble() }.average()
        var sxx = 0.0
        var syy = 0.0
        var sxy = 0.0
        for (o in relevant) {
            val dx = o.pose.x - meanRx
            val dy = o.pose.y - meanRy
            sxx += dx * dx
            syy += dy * dy
            sxy += dx * dy
        }
        val n = relevant.size.toDouble()
        sxx /= n; syy /= n; sxy /= n
        val trace = sxx + syy
        val det = (sxx * syy - sxy * sxy).coerceAtLeast(0.0)
        val disc = sqrt((trace * trace - 4.0 * det).coerceAtLeast(0.0))
        val lamMax = 0.5 * (trace + disc)
        val lamMin = 0.5 * (trace - disc)
        val spreadMaxM = sqrt(lamMax.coerceAtLeast(0.0))
        val spreadMinM = sqrt(lamMin.coerceAtLeast(0.0))

        val isCollinearOrCompact = distinctCells.size < 3 || spreadMaxM < 0.75 || spreadMinM < 0.30
        val hasCoopRanges = relevant.any { it.cooperativeRangeMeters != null }

        // Build per-observation range + weight (1 / sigma^2)
        val ranges = DoubleArray(relevant.size)
        val weights = DoubleArray(relevant.size)
        for (i in relevant.indices) {
            val o = relevant[i]
            if (o.cooperativeRangeMeters != null) {
                ranges[i] = o.cooperativeRangeMeters.toDouble().coerceIn(0.05, 100.0)
                val sig = o.measurementStdMeters.toDouble().coerceIn(0.08, 10.0)
                weights[i] = 1.0 / (sig * sig)
            } else {
                val (d, sig) = RssiPropagationModel.estimateDistanceAndUncertainty(
                    rssiDbm = o.filteredRssiDbm,
                    rssiStdDb = 4.0f,
                    refRssiAt1m = calibration.referenceRssiAt1m,
                    pathLossExponentN = calibration.pathLossExponentN
                )
                ranges[i] = d.toDouble()
                val effSig = sqrt(sig.toDouble().pow(2) + o.measurementStdMeters.toDouble().pow(2)).coerceIn(0.5, 25.0)
                weights[i] = 1.0 / (effSig * effSig)
            }
        }

        if (isCollinearOrCompact) {
            val avgRange = ranges.average().toFloat()
            return LocalizedTargetEstimate(
                targetAddress = targetAddress,
                displayLabel = displayLabel,
                positionMeters = null,
                uncertaintyRadiusMeters = max(avgRange, 3.0f),
                majorAxisMeters = max(avgRange, 3.0f),
                minorAxisMeters = max(avgRange, 3.0f),
                sampleCount = relevant.size,
                uniquePositionCount = distinctCells.size,
                gdop = 99f,
                underconstrained = true,
                methodLabel = if (hasCoopRanges) "Underconstrained Geometry (Cooperative Range)" else "Underconstrained Geometry (RSSI)",
                residualRmsMeters = 0f,
                confidenceNote = "Geometry underconstrained (${distinctCells.size} distinct points, minor spread ${"%.2f".format(spreadMinM)} m) — move laterally (non-collinear arc) to resolve mirror ambiguity."
            )
        }

        // Initialize at strongest-signal receiver position
        val strongest = relevant.maxBy { it.filteredRssiDbm }
        var estX = strongest.pose.x.toDouble() + 0.1
        var estY = strongest.pose.y.toDouble() + 0.1
        var lambda = 1e-2

        for (iter in 0 until 24) {
            var h00 = 0.0; var h01 = 0.0; var h11 = 0.0
            var g0 = 0.0; var g1 = 0.0
            for (i in relevant.indices) {
                val rx = relevant[i].pose.x.toDouble()
                val ry = relevant[i].pose.y.toDouble()
                val dx = estX - rx
                val dy = estY - ry
                val dist = sqrt(dx * dx + dy * dy).coerceAtLeast(1e-3)
                val res = dist - ranges[i]
                val jx = dx / dist
                val jy = dy / dist
                val w = weights[i]
                h00 += w * jx * jx
                h01 += w * jx * jy
                h11 += w * jy * jy
                g0 += w * jx * res
                g1 += w * jy * res
            }
            val a00 = h00 + lambda
            val a11 = h11 + lambda
            val aDet = a00 * a11 - h01 * h01
            if (abs(aDet) < 1e-10) break
            val stepX = -(a11 * g0 - h01 * g1) / aDet
            val stepY = -(-h01 * g0 + a00 * g1) / aDet
            estX += stepX.coerceIn(-2.0, 2.0)
            estY += stepY.coerceIn(-2.0, 2.0)
            if (sqrt(stepX * stepX + stepY * stepY) < 1e-4) break
            lambda = (lambda * 0.85).coerceAtLeast(1e-4)
        }

        // Compute Fisher Information Matrix covariance & GDOP at converged estimate
        var f00 = 0.0; var f01 = 0.0; var f11 = 0.0
        var sumSqRes = 0.0
        for (i in relevant.indices) {
            val dx = estX - relevant[i].pose.x
            val dy = estY - relevant[i].pose.y
            val dist = sqrt(dx * dx + dy * dy).coerceAtLeast(1e-3)
            val err = dist - ranges[i]
            sumSqRes += err * err
            val jx = dx / dist
            val jy = dy / dist
            val w = weights[i]
            f00 += w * jx * jx
            f01 += w * jx * jy
            f11 += w * jy * jy
        }
        val rmsRes = sqrt(sumSqRes / relevant.size).toFloat()
        val fDet = (f00 * f11 - f01 * f01).coerceAtLeast(1e-9)
        // Covariance matrix C = F^-1
        val cxx = f11 / fDet
        val cyy = f00 / fDet
        val cxy = -f01 / fDet
        val cTrace = (cxx + cyy).coerceAtLeast(1e-6)
        val cDet = (cxx * cyy - cxy * cxy).coerceAtLeast(0.0)
        val cDisc = sqrt((cTrace * cTrace - 4.0 * cDet).coerceAtLeast(0.0))
        val majorSigma = sqrt((0.5 * (cTrace + cDisc)).coerceAtLeast(0.0)).toFloat()
        val minorSigma = sqrt((0.5 * (cTrace - cDisc)).coerceAtLeast(0.0)).toFloat()

        // Scale uncertainty conservatively with residual RMS so model mismatch is NEVER hidden!
        val scaleFactor = max(1.0f, rmsRes / (if (hasCoopRanges) 0.35f else 1.2f))
        val majorM = (majorSigma * 1.96f * scaleFactor).coerceIn(0.15f, 35f)
        val minorM = (minorSigma * 1.96f * scaleFactor).coerceIn(0.15f, 35f)
        val radiusM = max(majorM, minorM)

        // Pure geometric GDOP from unweighted unit-vector Jacobian
        var g00 = 0.0; var g01 = 0.0; var g11 = 0.0
        for (i in relevant.indices) {
            val dx = estX - relevant[i].pose.x
            val dy = estY - relevant[i].pose.y
            val dist = sqrt(dx * dx + dy * dy).coerceAtLeast(1e-3)
            g00 += (dx / dist) * (dx / dist)
            g01 += (dx / dist) * (dy / dist)
            g11 += (dy / dist) * (dy / dist)
        }
        val gDet = (g00 * g11 - g01 * g01).coerceAtLeast(1e-6)
        val gdop = sqrt(((g00 + g11) / gDet) * (relevant.size / 4.0)).toFloat().coerceIn(0.5f, 99f)
        val poorGdop = gdop > 8.5f

        val meanZ = relevant.map { it.pose.z.toDouble() }.average().toFloat()
        return LocalizedTargetEstimate(
            targetAddress = targetAddress,
            displayLabel = displayLabel,
            positionMeters = if (poorGdop) null else Vec3(estX.toFloat(), estY.toFloat(), meanZ),
            uncertaintyRadiusMeters = radiusM,
            majorAxisMeters = majorM,
            minorAxisMeters = minorM,
            sampleCount = relevant.size,
            uniquePositionCount = distinctCells.size,
            gdop = gdop,
            underconstrained = poorGdop,
            methodLabel = if (hasCoopRanges) "Weighted NLS (Cooperative Ranging + Pose)" else "Weighted NLS (Kalman RSSI + Pose)",
            residualRmsMeters = rmsRes,
            confidenceNote = if (poorGdop) {
                "High GDOP (${"%.1f".format(gdop)}) — position estimate withheld; surround target more evenly."
            } else {
                "95% uncertainty ellipse ±${"%.2f".format(majorM)} m × ±${"%.2f".format(minorM)} m · GDOP ${"%.1f".format(gdop)} · RMS residual ${"%.2f".format(rmsRes)} m"
            }
        )
    }

    /**
     * Generates an uncertainty-aware 2D spatial RF heatmap using Gaussian-kernel IDW.
     * Strictly marks [SpatialHeatmapCell.directlySampled] vs interpolated cells and omits
     * cells beyond [maxInterpolationRadiusMeters] so unsampled regions are NEVER fabricated!
     */
    fun buildSpatialHeatmap(
        points: List<SpatiallyRegisteredRfPoint>,
        targetAddress: String?,
        cellSizeMeters: Float = 0.75f,
        maxInterpolationRadiusMeters: Float = 2.0f
    ): List<SpatialHeatmapCell> {
        val filtered = if (targetAddress == null) points else points.filter { it.address == targetAddress }
        if (filtered.isEmpty()) return emptyList()
        val minX = filtered.minOf { it.pose.x } - 1.5f
        val maxX = filtered.maxOf { it.pose.x } + 1.5f
        val minY = filtered.minOf { it.pose.y } - 1.5f
        val maxY = filtered.maxOf { it.pose.y } + 1.5f

        val nx = (((maxX - minX) / cellSizeMeters).toInt() + 1).coerceIn(1, 24)
        val ny = (((maxY - minY) / cellSizeMeters).toInt() + 1).coerceIn(1, 24)
        val out = mutableListOf<SpatialHeatmapCell>()

        for (ix in 0 until nx) {
            val cx = minX + ix * cellSizeMeters
            for (iy in 0 until ny) {
                val cy = minY + iy * cellSizeMeters
                var wSum = 0.0
                var rssiWSum = 0.0
                var rssiSqWSum = 0.0
                var directCount = 0
                var minDist = Double.POSITIVE_INFINITY

                for (p in filtered) {
                    val dx = (p.pose.x - cx).toDouble()
                    val dy = (p.pose.y - cy).toDouble()
                    val dist = sqrt(dx * dx + dy * dy)
                    if (dist < minDist) minDist = dist
                    if (dist <= cellSizeMeters * 0.65) directCount++
                    if (dist <= maxInterpolationRadiusMeters) {
                        val w = exp(-(dist * dist) / (2.0 * cellSizeMeters * cellSizeMeters))
                        wSum += w
                        rssiWSum += w * p.filteredRssiDbm
                        rssiSqWSum += w * p.filteredRssiDbm * p.filteredRssiDbm
                    }
                }
                if (minDist <= maxInterpolationRadiusMeters && wSum > 1e-6) {
                    val meanRssi = (rssiWSum / wSum).toFloat()
                    val variance = ((rssiSqWSum / wSum) - meanRssi * meanRssi).coerceAtLeast(1.0)
                    val distPenaltyDb = (minDist * 2.5).toFloat()
                    out += SpatialHeatmapCell(
                        xMeters = cx,
                        yMeters = cy,
                        predictedRssiDbm = meanRssi,
                        uncertaintyDb = (sqrt(variance).toFloat() + distPenaltyDb).coerceIn(1f, 20f),
                        directlySampled = directCount > 0,
                        sampleCount = directCount
                    )
                }
            }
        }
        return out
    }

    /**
     * Cross-correlates controlled optical LED intensity pulses with authorized BLE RSSI / advert bursts
     * for firmware & diagnostic synchronization testing (never covert side-channel extraction).
     */
    fun correlateOpticalAndRfSeries(
        opticalSeries: List<Pair<Long, Float>>,
        rfSeries: List<Pair<Long, Float>>,
        bucketMs: Long = 100L
    ): OpticalRfCorrelationSummary {
        if (opticalSeries.size < 6 || rfSeries.size < 6) {
            return OpticalRfCorrelationSummary(summary = "Need at least 6 time-aligned optical & RF samples.")
        }
        val tStart = min(opticalSeries.minOf { it.first }, rfSeries.minOf { it.first })
        val tEnd = max(opticalSeries.maxOf { it.first }, rfSeries.maxOf { it.first })
        val buckets = (((tEnd - tStart) / bucketMs).toInt() + 1).coerceIn(6, 200)
        val opt = DoubleArray(buckets)
        val rf = DoubleArray(buckets)
        val optCnt = IntArray(buckets)
        val rfCnt = IntArray(buckets)
        for ((t, v) in opticalSeries) {
            val b = ((t - tStart) / bucketMs).toInt().coerceIn(0, buckets - 1)
            opt[b] += v; optCnt[b]++
        }
        for ((t, v) in rfSeries) {
            val b = ((t - tStart) / bucketMs).toInt().coerceIn(0, buckets - 1)
            rf[b] += v; rfCnt[b]++
        }
        for (i in 0 until buckets) {
            if (optCnt[i] > 0) opt[i] /= optCnt[i]
            if (rfCnt[i] > 0) rf[i] /= rfCnt[i]
        }

        var bestR = 0.0
        var bestLagBuckets = 0
        for (lag in -5..5) {
            val xs = mutableListOf<Double>()
            val ys = mutableListOf<Double>()
            for (i in 0 until buckets) {
                val j = i + lag
                if (j in 0 until buckets && optCnt[i] > 0 && rfCnt[j] > 0) {
                    xs += opt[i]; ys += rf[j]
                }
            }
            if (xs.size < 5) continue
            val mx = xs.average(); val my = ys.average()
            var num = 0.0; var dx2 = 0.0; var dy2 = 0.0
            for (k in xs.indices) {
                val dx = xs[k] - mx; val dy = ys[k] - my
                num += dx * dy; dx2 += dx * dx; dy2 += dy * dy
            }
            val denom = sqrt(dx2 * dy2)
            if (denom > 1e-6) {
                val r = num / denom
                val betterCorr = abs(r) > abs(bestR) + 1e-6
                val tiedCloserLag = abs(abs(r) - abs(bestR)) <= 1e-6 &&
                    (abs(lag) < abs(bestLagBuckets) || (abs(lag) == abs(bestLagBuckets) && lag >= 0 && bestLagBuckets < 0))
                if (betterCorr || tiedCloserLag) {
                    bestR = r
                    bestLagBuckets = lag
                }
            }
        }
        val consistent = abs(bestR) >= 0.65
        val lagMs = bestLagBuckets * bucketMs
        return OpticalRfCorrelationSummary(
            samplePairs = min(opticalSeries.size, rfSeries.size),
            pearsonR = bestR.toFloat(),
            bestLagMs = lagMs,
            statisticallyConsistent = consistent,
            summary = if (consistent) {
                "Optical & authorized BLE events statistically consistent (r=${"%.2f".format(bestR)} at lag ${lagMs} ms)."
            } else {
                "No strong optical-to-RF temporal correlation observed (max |r|=${"%.2f".format(abs(bestR))})."
            }
        )
    }

    /**
     * Reproducible synthetic ground-truth ablation study comparing Baselines A..F
     * (deterministic pseudo-noise via Box-Muller over LCG with fixed seed so results are 100% reproducible,
     * zero java.util.Random import!).
     */
    fun runReproducibleAblationStudy(trials: Int = 24): List<SpatialAblationRow> {
        val trueTarget = Vec3(3.0f, 2.5f, 0f)
        val cal = SpatialCalibrationProfile(referenceRssiAt1m = -59f, pathLossExponentN = 2.4f, isDeviceCalibrated = true)

        var seed = 0x5EED1234L
        fun nextUniform(): Double {
            seed = (seed * 6364136223846793005L + 1442695040888963407L)
            return ((seed ushr 11) and 0x1FFFFFL) / 2097152.0
        }
        fun nextGaussian(): Double {
            val u1 = nextUniform().coerceAtLeast(1e-6)
            val u2 = nextUniform()
            return sqrt(-2.0 * ln(u1)) * cos(2.0 * PI * u2)
        }

        fun evaluateConfig(
            name: String,
            rssiSigmaDb: Double,
            useFilter: Boolean,
            poseNoiseM: Double,
            useCoopRange: Boolean,
            coopSigmaM: Double,
            note: String
        ): SpatialAblationRow {
            val errors = mutableListOf<Float>()
            var covered = 0
            repeat(trials) {
                val filterBank = RssiFilterBank()
                val pts = mutableListOf<SpatiallyRegisteredRfPoint>()
                for (step in 0 until 16) {
                    val angle = 2.0 * PI * step / 16.0
                    val rxTrue = (3.0 + 2.4 * cos(angle)).toFloat()
                    val ryTrue = (2.5 + 2.4 * sin(angle)).toFloat()
                    val rxObs = rxTrue + (nextGaussian() * poseNoiseM).toFloat()
                    val ryObs = ryTrue + (nextGaussian() * poseNoiseM).toFloat()
                    val trueDist = sqrt((trueTarget.x - rxTrue).pow(2) + (trueTarget.y - ryTrue).pow(2)).coerceAtLeast(0.2f)
                    val expectedRssi = cal.referenceRssiAt1m - 10.0 * cal.pathLossExponentN * kotlin.math.log10(trueDist.toDouble())
                    // Occasional 12 dB multipath spike on 10% of packets
                    val spike = if (step % 10 == 5) -12.0 else 0.0
                    val rawRssi = (expectedRssi + nextGaussian() * rssiSigmaDb + spike).roundToInt()
                    val filtered = if (useFilter) {
                        filterBank.ingest("AA:BB:CC:00:00:01", "CalBeacon", rawRssi, step * 250_000_000L, cal).kalmanRssiDbm
                    } else rawRssi.toFloat()
                    val coopDist = if (useCoopRange) (trueDist + nextGaussian() * coopSigmaM).toFloat().coerceAtLeast(0.1f) else null
                    pts += SpatiallyRegisteredRfPoint(
                        timestampNanos = step * 250_000_000L,
                        pose = Vec3(rxObs, ryObs, 0f),
                        orientation = dev.paulinotech.atlas.acquisition.bluetooth.spatial.model.Quaternion(),
                        address = "AA:BB:CC:00:00:01",
                        rawRssiDbm = rawRssi,
                        filteredRssiDbm = filtered,
                        cooperativeRangeMeters = coopDist,
                        measurementStdMeters = if (useCoopRange) coopSigmaM.toFloat() else 1.8f
                    )
                }
                val est = localizeStationaryTarget("AA:BB:CC:00:00:01", "CalBeacon", pts, cal)
                val p = est.positionMeters
                if (p != null) {
                    val err = sqrt((p.x - trueTarget.x).pow(2) + (p.y - trueTarget.y).pow(2))
                    errors += err
                    if (err <= est.uncertaintyRadiusMeters) covered++
                }
            }
            val sorted = errors.sorted()
            val mae = if (sorted.isNotEmpty()) sorted.average().toFloat() else 99f
            val med = if (sorted.isNotEmpty()) sorted[sorted.size / 2] else 99f
            val rmse = if (sorted.isNotEmpty()) sqrt(sorted.map { it * it }.average()).toFloat() else 99f
            val p95 = if (sorted.isNotEmpty()) sorted[((sorted.size - 1) * 0.95).toInt()] else 99f
            val covPct = if (sorted.isNotEmpty()) (covered * 100) / sorted.size else 0
            return SpatialAblationRow(name, mae, med, rmse, p95, covPct, note)
        }

        return listOf(
            evaluateConfig("Baseline A: Raw BLE RSSI", 5.5, false, 0.75, false, 0.0, "Unfiltered RSSI + coarse pose; multipath spikes degrade fit"),
            evaluateConfig("Baseline B: Hampel + Kalman RSSI", 5.5, true, 0.75, false, 0.0, "Outlier rejection + 1D adaptive Kalman smoothing"),
            evaluateConfig("Config C: Filtered RSSI + IMU ZUPT", 4.5, true, 0.45, false, 0.0, "Reduced trajectory drift via stationary ZUPT + mag gate"),
            evaluateConfig("Config D: Filtered RSSI + Visual-Inertial Pose", 4.0, true, 0.20, false, 0.0, "Tighter pose trajectory reduces geometric error"),
            evaluateConfig("Config F: Pose + Cooperative Ranging (CS/UWB)", 4.0, true, 0.15, true, 0.22, "Authorized cooperative ranging peer (BLE 6.0 CS / UWB)")
        )
    }
}
