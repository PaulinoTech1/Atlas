package dev.paulinotech.atlas.acquisition.bluetooth.spatial.radio

import dev.paulinotech.atlas.acquisition.bluetooth.spatial.model.FilteredRssiState
import dev.paulinotech.atlas.acquisition.bluetooth.spatial.model.SpatialCalibrationProfile
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Bounded per-device BLE RSSI processing pipeline:
 * - Preserves raw RSSI separately from filtered values
 * - Median filter + Hampel MAD outlier rejection + Exponential Moving Average + 1D Adaptive Kalman Filter
 * - Configurable log-distance path-loss distance estimate with explicit uncertainty interval
 *   (NEVER treats RSSI as a precise range measurement!)
 */
class RssiFilterBank(private val windowSize: Int = 32) {

    private class DeviceFilterState(
        val address: String,
        var displayName: String,
        val rawWindow: ArrayDeque<Int> = ArrayDeque(),
        var ema: Float = Float.NaN,
        var kalmanX: Float = Float.NaN,
        var kalmanP: Float = 9.0f,
        var sampleCount: Int = 0,
        var outliersRejected: Int = 0,
        var lastNanos: Long = 0L
    )

    private val states = LinkedHashMap<String, DeviceFilterState>()

    @Synchronized
    fun clear() {
        states.clear()
    }

    @Synchronized
    fun ingest(
        address: String,
        displayName: String,
        rawRssiDbm: Int,
        timestampNanos: Long,
        calibration: SpatialCalibrationProfile
    ): FilteredRssiState {
        val st = states.getOrPut(address) { DeviceFilterState(address, displayName) }
        if (displayName.isNotBlank()) st.displayName = displayName
        st.sampleCount++
        st.lastNanos = timestampNanos

        if (st.rawWindow.size >= windowSize) st.rawWindow.removeFirst()
        st.rawWindow.addLast(rawRssiDbm)

        val sorted = st.rawWindow.sorted()
        val median = sorted[sorted.size / 2].toFloat()

        // Hampel filter (MAD robust outlier detection)
        val absDevs = sorted.map { abs(it - median) }.sorted()
        val mad = absDevs[absDevs.size / 2].coerceAtLeast(1.5f)
        val robustSigma = (1.4826f * mad).coerceAtLeast(2.5f)
        val isOutlier = st.rawWindow.size >= 5 && abs(rawRssiDbm - median) > 3.0f * robustSigma
        val hampelVal = if (isOutlier) {
            st.outliersRejected++
            median
        } else {
            rawRssiDbm.toFloat()
        }

        // EMA (alpha = 0.25)
        st.ema = if (st.ema.isNaN()) hampelVal else (st.ema * 0.75f + hampelVal * 0.25f)

        // 1D Adaptive Kalman Filter (measurement variance R adapts from sample variance!)
        val mean = st.rawWindow.average().toFloat()
        val variance = if (st.rawWindow.size >= 2) {
            st.rawWindow.map { (it - mean) * (it - mean) }.average().toFloat().coerceAtLeast(1.0f)
        } else 9.0f
        val qProcess = 0.45f
        val rMeas = variance.coerceIn(2.0f, 36.0f)
        if (st.kalmanX.isNaN()) {
            st.kalmanX = hampelVal
            st.kalmanP = rMeas
        } else {
            val pPred = st.kalmanP + qProcess
            val kGain = pPred / (pPred + rMeas)
            st.kalmanX += kGain * (hampelVal - st.kalmanX)
            st.kalmanP = (1f - kGain) * pPred
        }

        val (rangeM, rangeStdM) = RssiPropagationModel.estimateDistanceAndUncertainty(
            rssiDbm = st.kalmanX,
            rssiStdDb = sqrt(variance),
            refRssiAt1m = calibration.referenceRssiAt1m,
            pathLossExponentN = calibration.pathLossExponentN
        )
        val stability = (1f / (1f + sqrt(variance) / 5f)).coerceIn(0.05f, 1f)

        return FilteredRssiState(
            address = address,
            displayName = st.displayName,
            rawRssiDbm = rawRssiDbm,
            medianRssiDbm = median,
            hampelFilteredDbm = hampelVal,
            emaRssiDbm = st.ema,
            kalmanRssiDbm = st.kalmanX,
            varianceDbSq = variance,
            stabilityScore = stability,
            sampleCount = st.sampleCount,
            outliersRejected = st.outliersRejected,
            estimatedRangeMeters = rangeM,
            rangeUncertaintyMeters = rangeStdM,
            pathLossModelLabel = "${calibration.environmentPreset} (A=${calibration.referenceRssiAt1m.toInt()} dBm, n=${"%.1f".format(calibration.pathLossExponentN)})",
            lastObservedNanos = timestampNanos,
            ageMs = 0L
        )
    }

    @Synchronized
    fun snapshotAll(nowNanos: Long, calibration: SpatialCalibrationProfile): List<FilteredRssiState> {
        return states.values.mapNotNull { st ->
            val lastRaw = st.rawWindow.lastOrNull() ?: return@mapNotNull null
            val sorted = st.rawWindow.sorted()
            val median = sorted[sorted.size / 2].toFloat()
            val mean = st.rawWindow.average().toFloat()
            val variance = if (st.rawWindow.size >= 2) {
                st.rawWindow.map { (it - mean) * (it - mean) }.average().toFloat().coerceAtLeast(1.0f)
            } else 9.0f
            val (rangeM, rangeStdM) = RssiPropagationModel.estimateDistanceAndUncertainty(
                rssiDbm = if (st.kalmanX.isNaN()) lastRaw.toFloat() else st.kalmanX,
                rssiStdDb = sqrt(variance),
                refRssiAt1m = calibration.referenceRssiAt1m,
                pathLossExponentN = calibration.pathLossExponentN
            )
            val ageMs = ((nowNanos - st.lastNanos).coerceAtLeast(0L)) / 1_000_000L
            FilteredRssiState(
                address = st.address,
                displayName = st.displayName,
                rawRssiDbm = lastRaw,
                medianRssiDbm = median,
                hampelFilteredDbm = median,
                emaRssiDbm = if (st.ema.isNaN()) lastRaw.toFloat() else st.ema,
                kalmanRssiDbm = if (st.kalmanX.isNaN()) lastRaw.toFloat() else st.kalmanX,
                varianceDbSq = variance,
                stabilityScore = (1f / (1f + sqrt(variance) / 5f)).coerceIn(0.05f, 1f),
                sampleCount = st.sampleCount,
                outliersRejected = st.outliersRejected,
                estimatedRangeMeters = rangeM,
                rangeUncertaintyMeters = rangeStdM,
                pathLossModelLabel = "${calibration.environmentPreset} (A=${calibration.referenceRssiAt1m.toInt()}, n=${"%.1f".format(calibration.pathLossExponentN)})",
                lastObservedNanos = st.lastNanos,
                ageMs = ageMs
            )
        }.sortedByDescending { it.kalmanRssiDbm }
    }
}

object RssiPropagationModel {
    data class EnvironmentPreset(val label: String, val refRssiAt1m: Float, val pathLossN: Float)

    val PRESETS = listOf(
        EnvironmentPreset("Open Space (LoS)", -58f, 2.0f),
        EnvironmentPreset("Office / Mixed Indoor", -59f, 2.4f),
        EnvironmentPreset("Server Room / Metal Rack", -61f, 3.0f),
        EnvironmentPreset("Obstructed / Multi-Wall", -60f, 3.4f)
    )

    /**
     * Log-distance path-loss estimator:
     *   d = d0 * 10^((A - RSSI) / (10 * n))
     * Propagates RSSI noise standard deviation into an explicit asymmetric/conservative distance uncertainty.
     */
    fun estimateDistanceAndUncertainty(
        rssiDbm: Float,
        rssiStdDb: Float,
        refRssiAt1m: Float = -59f,
        pathLossExponentN: Float = 2.4f
    ): Pair<Float, Float> {
        val n = pathLossExponentN.coerceIn(1.5f, 5.0f).toDouble()
        val expCenter = ((refRssiAt1m - rssiDbm) / (10.0 * n)).coerceIn(-1.2, 2.2)
        val dist = 10.0.pow(expCenter).toFloat().coerceIn(0.15f, 80f)
        val sigmaDb = rssiStdDb.coerceIn(2.0f, 15.0f).toDouble()
        val dPlus = 10.0.pow(((refRssiAt1m - (rssiDbm - sigmaDb)) / (10.0 * n)).coerceIn(-1.2, 2.4)).toFloat()
        val dMinus = 10.0.pow(((refRssiAt1m - (rssiDbm + sigmaDb)) / (10.0 * n)).coerceIn(-1.2, 2.4)).toFloat()
        val stdM = ((dPlus - dMinus) * 0.5f).coerceIn(0.35f, 35f)
        return dist to stdM
    }
}
