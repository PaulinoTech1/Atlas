package dev.paulinotech.atlas.acquisition.lab

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import androidx.compose.runtime.Immutable
import kotlin.math.abs

@Immutable
data class ThermalPowerUiState(
    val running: Boolean = false,
    val useFahrenheit: Boolean = false,
    // Multi-point hardware temperatures (Celsius)
    val baroDieTempC: Float? = null,
    val imuDieTempC: Float? = null,
    val batteryTempC: Float? = null,
    val thermalGradientC: Float? = null,
    val tempSlopeCPerMin: Float? = null,
    // SoC thermal status & headroom
    val thermalStatusLabel: String = "Nominal",
    val thermalHeadroom: Float? = null,
    val throttleSummary: String = "",
    // Live Power / Wattmeter
    val voltageV: Float? = null,
    val currentMa: Float? = null,
    val avgCurrentMa: Float? = null,
    val powerWatts: Float? = null,
    val batteryPct: Int? = null,
    val chargeCounterMah: Int? = null,
    val cycleCount: Int? = null,
    val chargeSource: String = "Battery",
    val batteryHealth: String = "Unknown",
    // History sparklines (last 60 samples)
    val tempHistoryC: List<Float> = emptyList(),
    val powerHistoryW: List<Float> = emptyList(),
    // Pixel Melexis MLX90632 FIR companion status
    val hasMlx90632Hardware: Boolean = false,
    val pixelThermometerInstalled: Boolean = false,
    val status: String = "Thermal & Wattmeter Lab idle"
)

/**
 * Pixel 10 Pro XL Thermal, Multi-Die Thermometer & Live Wattmeter Lab (zero runtime permissions).
 *
 * Reads every unrestricted hardware thermometer simultaneously:
 * - Goermicro SPL07003 Barometer Die Temp (type 65539)
 * - InvenSense ICM45631 IMU Die Temp (type 65538)
 * - Battery Pack Thermistor (BatteryManager.EXTRA_TEMPERATURE)
 * - Tensor G5 SoC Thermal Status, Headroom & Thresholds (PowerManager)
 * - Live Wattmeter (Pack Voltage × Instantaneous Current = Real-Time Watts, mAh, Cycle Count)
 * Plus detects Pixel's Melexis MLX90632 non-contact FIR sensor & provides 1-tap launch to Pixel Thermometer.
 */
class ThermalPowerLabMonitor(context: Context) {
    private val app = context.applicationContext
    private val sensorMgr = app.getSystemService(SensorManager::class.java)
    private val batteryMgr = app.getSystemService(BatteryManager::class.java)
    private val powerMgr = app.getSystemService(PowerManager::class.java)
    private val handler = Handler(Looper.getMainLooper())

    private var sensorListener: SensorEventListener? = null
    private var pollRunnable: Runnable? = null
    private var latestBaroC: Float? = null
    private var latestImuC: Float? = null
    private val tempHist = ArrayDeque<Float>(64)
    private val powerHist = ArrayDeque<Float>(64)
    private var startTimeMs = 0L
    private var startTempC: Float? = null

    fun inspectStatic(): ThermalPowerUiState {
        val all = sensorMgr?.getSensorList(Sensor.TYPE_ALL).orEmpty()
        val hasFir = all.any { it.stringType?.contains("fir_temperature", true) == true }
        val thermInstalled = app.packageManager.getLaunchIntentForPackage(PIXEL_THERMOMETER_PKG) != null
        return ThermalPowerUiState(
            hasMlx90632Hardware = hasFir,
            pixelThermometerInstalled = thermInstalled
        )
    }

    fun launchPixelThermometer(): Boolean {
        val intent = app.packageManager.getLaunchIntentForPackage(PIXEL_THERMOMETER_PKG) ?: return false
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            app.startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    fun start(onUpdate: (ThermalPowerUiState) -> Unit): Boolean {
        stop()
        val base = inspectStatic()
        latestBaroC = null
        latestImuC = null
        tempHist.clear()
        powerHist.clear()
        startTimeMs = System.currentTimeMillis()
        startTempC = null

        val all = sensorMgr?.getSensorList(Sensor.TYPE_ALL).orEmpty()
        val baroTemp = all.firstOrNull { it.type == PixelOpticalEnvMonitor.TYPE_PIXEL_BARO_TEMP }
        val imuTemp = all.firstOrNull { it.type == PixelOpticalEnvMonitor.TYPE_PIXEL_GYRO_TEMP }

        val l = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                when (event.sensor.type) {
                    PixelOpticalEnvMonitor.TYPE_PIXEL_BARO_TEMP -> latestBaroC = event.values.firstOrNull()
                    PixelOpticalEnvMonitor.TYPE_PIXEL_GYRO_TEMP -> latestImuC = event.values.firstOrNull()
                }
            }
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
        }
        sensorListener = l
        if (baroTemp != null) sensorMgr?.registerListener(l, baroTemp, SensorManager.SENSOR_DELAY_UI)
        if (imuTemp != null) sensorMgr?.registerListener(l, imuTemp, SensorManager.SENSOR_DELAY_UI)

        val poller = object : Runnable {
            override fun run() {
                onUpdate(sampleSnapshot(base))
                handler.postDelayed(this, 1000L)
            }
        }
        pollRunnable = poller
        handler.post(poller)
        return true
    }

    private fun sampleSnapshot(base: ThermalPowerUiState): ThermalPowerUiState {
        val batIntent = try { app.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) } catch (_: Exception) { null }
        val batTempC = batIntent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
            ?.takeIf { it != Int.MIN_VALUE }?.div(10f)
        val voltageMv = batIntent?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1)?.takeIf { it > 0 }
        val voltageV = voltageMv?.div(1000f)
        val level = batIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)?.takeIf { it >= 0 }
        val scale = batIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100)?.coerceAtLeast(1) ?: 100
        val pct = level?.let { (it * 100) / scale }
        val plugged = batIntent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
        val chargeSrc = when (plugged) {
            BatteryManager.BATTERY_PLUGGED_AC -> "AC / USB-PD"
            BatteryManager.BATTERY_PLUGGED_USB -> "USB Host"
            BatteryManager.BATTERY_PLUGGED_WIRELESS -> "Wireless / Qi"
            BatteryManager.BATTERY_PLUGGED_DOCK -> "Dock"
            else -> "Discharging"
        }
        val healthCode = batIntent?.getIntExtra(BatteryManager.EXTRA_HEALTH, BatteryManager.BATTERY_HEALTH_UNKNOWN)
            ?: BatteryManager.BATTERY_HEALTH_UNKNOWN
        val healthStr = when (healthCode) {
            BatteryManager.BATTERY_HEALTH_GOOD -> "Good"
            BatteryManager.BATTERY_HEALTH_OVERHEAT -> "Overheat"
            BatteryManager.BATTERY_HEALTH_COLD -> "Cold"
            BatteryManager.BATTERY_HEALTH_OVER_VOLTAGE -> "Over-Voltage"
            BatteryManager.BATTERY_HEALTH_DEAD -> "Degraded"
            else -> "Unknown"
        }
        val cycleCount = if (Build.VERSION.SDK_INT >= 34) {
            batIntent?.getIntExtra(BatteryManager.EXTRA_CYCLE_COUNT, -1)?.takeIf { it >= 0 }
        } else null

        val curNowUa = batteryMgr?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
            ?.takeIf { it != Int.MIN_VALUE && it != 0 }
        val curAvgUa = batteryMgr?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_AVERAGE)
            ?.takeIf { it != Int.MIN_VALUE && it != 0 }
        val chargeCounterUah = batteryMgr?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)
            ?.takeIf { it != Int.MIN_VALUE && it > 0 }

        // Normalize microamps -> milliamps (Pixel reports uA; negative = discharging on Pixel kernel, positive = charging)
        val currentMa = curNowUa?.let { it / 1000f }
        val avgMa = curAvgUa?.let { it / 1000f }
        val powerW = if (voltageV != null && currentMa != null) (voltageV * currentMa) / 1000f else null

        val primaryTemp = latestImuC ?: latestBaroC ?: batTempC
        if (primaryTemp != null) {
            if (startTempC == null) startTempC = primaryTemp
            if (tempHist.size >= 60) tempHist.removeFirst()
            tempHist.addLast(primaryTemp)
        }
        if (powerW != null) {
            if (powerHist.size >= 60) powerHist.removeFirst()
            powerHist.addLast(powerW)
        }

        val elapsedMin = ((System.currentTimeMillis() - startTimeMs) / 60_000f)
        val slope = if (primaryTemp != null && startTempC != null && elapsedMin >= 0.08f) {
            (primaryTemp - startTempC!!) / elapsedMin
        } else null

        val gradient = if (latestImuC != null && batTempC != null) latestImuC!! - batTempC else null
        val thermalStatus = when (powerMgr?.currentThermalStatus) {
            PowerManager.THERMAL_STATUS_NONE -> "Nominal (0)"
            PowerManager.THERMAL_STATUS_LIGHT -> "Light (1)"
            PowerManager.THERMAL_STATUS_MODERATE -> "Moderate (2)"
            PowerManager.THERMAL_STATUS_SEVERE -> "Severe (3)"
            PowerManager.THERMAL_STATUS_CRITICAL -> "Critical (4)"
            PowerManager.THERMAL_STATUS_EMERGENCY -> "Emergency (5)"
            else -> "Nominal"
        }
        val headroom = try { powerMgr?.getThermalHeadroom(10)?.takeIf { !it.isNaN() } } catch (_: Exception) { null }
        val throttleInfo = if (Build.VERSION.SDK_INT >= 35) {
            try {
                val map = powerMgr?.thermalHeadroomThresholds.orEmpty()
                val mod = map[PowerManager.THERMAL_STATUS_MODERATE]
                val sev = map[PowerManager.THERMAL_STATUS_SEVERE]
                if (mod != null && sev != null) "Throttle thresholds: Mod ${"%.2f".format(mod)} / Sev ${"%.2f".format(sev)}" else ""
            } catch (_: Exception) { "" }
        } else ""

        val statusSummary = buildString {
            append("Thermal: $thermalStatus")
            headroom?.let { append(" · Headroom ${"%.2f".format(it)}") }
            powerW?.let {
                val verb = if (plugged != 0 && it > 0f) "Charging" else "Draw"
                append(" · $verb ${"%.2f".format(abs(it))} W")
            }
        }

        return base.copy(
            running = true,
            baroDieTempC = latestBaroC,
            imuDieTempC = latestImuC,
            batteryTempC = batTempC,
            thermalGradientC = gradient,
            tempSlopeCPerMin = slope,
            thermalStatusLabel = thermalStatus,
            thermalHeadroom = headroom,
            throttleSummary = throttleInfo,
            voltageV = voltageV,
            currentMa = currentMa,
            avgCurrentMa = avgMa,
            powerWatts = powerW,
            batteryPct = pct,
            chargeCounterMah = chargeCounterUah?.div(1000),
            cycleCount = cycleCount,
            chargeSource = chargeSrc,
            batteryHealth = healthStr,
            tempHistoryC = tempHist.toList(),
            powerHistoryW = powerHist.toList(),
            status = statusSummary
        )
    }

    fun stop() {
        pollRunnable?.let { handler.removeCallbacks(it) }
        pollRunnable = null
        val l = sensorListener
        sensorListener = null
        if (l != null) {
            try { sensorMgr?.unregisterListener(l) } catch (_: Exception) {}
        }
    }

    companion object {
        const val PIXEL_THERMOMETER_PKG = "com.google.android.apps.pixel.health"

        fun formatTemp(celsius: Float?, fahrenheit: Boolean): String {
            if (celsius == null) return "—"
            return if (fahrenheit) "${"%.1f".format(celsius * 9f / 5f + 32f)} °F"
            else "${"%.2f".format(celsius)} °C"
        }
    }
}
