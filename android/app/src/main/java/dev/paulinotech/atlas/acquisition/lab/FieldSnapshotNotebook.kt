package dev.paulinotech.atlas.acquisition.lab

import android.content.Context
import androidx.compose.runtime.Immutable
import dev.paulinotech.atlas.security.TitanFileEnvelope
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Immutable
data class FieldSnapshot(
    val id: Long,
    val timestampLabel: String,
    val note: String,
    val summary: String,
    val thermalLine: String,
    val rfNetLine: String,
    val sensorLine: String
)

@Immutable
data class FieldNotebookUiState(
    val snapshots: List<FieldSnapshot> = emptyList(),
    val status: String = "Tap 'Capture Field Snapshot' to log all live Pixel sensors, thermal/power & RF state."
)

/**
 * Local persistent Field Telemetry Notebook (saved in app-private filesDir/atlas_field_notebook.tsv).
 * Zero permissions required; supports 1-tap Markdown & JSON clipboard export (pure Kotlin, JVM-testable).
 */
object FieldSnapshotNotebook {
    private val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)

    private fun file(context: Context) = File(context.applicationContext.filesDir, "atlas_field_notebook.tsv")

    fun load(context: Context): List<FieldSnapshot> {
        val f = file(context)
        val raw = TitanFileEnvelope.readTextWithLegacyMigration(context, f) ?: return emptyList()
        if (raw.isBlank()) return emptyList()
        return try {
            raw.lines().mapNotNull { line ->
                val parts = line.split("\t")
                if (parts.size < 7) null
                else FieldSnapshot(
                    id = parts[0].toLongOrNull() ?: 0L,
                    timestampLabel = parts[1],
                    note = parts[2],
                    summary = parts[3],
                    thermalLine = parts[4],
                    rfNetLine = parts[5],
                    sensorLine = parts[6]
                )
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun saveAll(context: Context, list: List<FieldSnapshot>) {
        try {
            fun clean(s: String) = s.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ')
            val lines = list.take(50).joinToString("\n") { s ->
                listOf(s.id.toString(), clean(s.timestampLabel), clean(s.note), clean(s.summary),
                    clean(s.thermalLine), clean(s.rfNetLine), clean(s.sensorLine)).joinToString("\t")
            }
            TitanFileEnvelope.writeEncryptedText(context, file(context), lines)
        } catch (_: Exception) {}
    }

    fun createSnapshot(state: HardwareLabUiState, note: String): FieldSnapshot {
        val now = System.currentTimeMillis()
        val ts = fmt.format(Date(now))
        val tp = state.thermalPower
        val thermal = buildString {
            append("IMU ${ThermalPowerLabMonitor.formatTemp(tp.imuDieTempC, tp.useFahrenheit)}")
            append(" · Baro ${ThermalPowerLabMonitor.formatTemp(tp.baroDieTempC, tp.useFahrenheit)}")
            append(" · Bat ${ThermalPowerLabMonitor.formatTemp(tp.batteryTempC, tp.useFahrenheit)}")
            tp.powerWatts?.let { append(" · ${"%.2f".format(it)} W") }
            tp.batteryPct?.let { append(" ($it%)") }
        }
        val rfNet = buildString {
            append(state.netToolkit.linkSummary.take(80))
            if (state.gnss.satellites.isNotEmpty()) {
                append(" | GNSS ${state.gnss.usedInFixCount}/${state.gnss.satellites.size} fix")
            }
            if (state.gnss.fixLat != null && state.gnss.fixLon != null) {
                append(" (${"%.5f".format(state.gnss.fixLat)}, ${"%.5f".format(state.gnss.fixLon)})")
            }
        }
        val sensors = buildString {
            val parts = mutableListOf<String>()
            if (state.emf.running) parts += "EMF ${"%.1f".format(state.emf.magnitudeUt)} µT"
            state.opticalEnv.pressureHpa?.let { parts += "Baro ${"%.1f".format(it)} hPa" }
            if (state.compass.running) parts += "Hdg ${(state.compass.trueHeadingDeg ?: state.compass.magneticHeadingDeg).toInt()}° ${state.compass.cardinalLabel}"
            if (state.vibration.running) parts += "Vib ${"%.1f".format(state.vibration.dominantHz)} Hz (${state.vibration.tpuClass})"
            if (state.spl.running) parts += "SPL ${"%.1f".format(state.spl.splDb)} dB"
            state.tripwire.cctKelvin?.let { parts += "Light ${it}K" }
            append(parts.joinToString(" · ").ifEmpty { "No continuous sensors active" })
        }
        val cleanNote = note.trim().ifEmpty { "Field Check" }
        return FieldSnapshot(
            id = now,
            timestampLabel = ts,
            note = cleanNote,
            summary = "$ts · $cleanNote",
            thermalLine = thermal,
            rfNetLine = rfNet,
            sensorLine = sensors
        )
    }

    private val GPS_COORD_REGEX = Regex("""\(-?\d{1,3}\.\d{3,},\s*-?\d{1,3}\.\d{3,}\)""")

    fun sanitizeRfNetForExport(rfNetLine: String, includeGps: Boolean): String =
        if (includeGps) rfNetLine else GPS_COORD_REGEX.replace(rfNetLine, "([GPS REDACTED])")

    fun exportMarkdown(snapshots: List<FieldSnapshot>, includeGps: Boolean = false): String = buildString {
        appendLine("# Atlas Pixel Field Notebook")
        snapshots.forEach { s ->
            appendLine("## ${s.timestampLabel} — ${s.note}")
            appendLine("- **Thermal/Power:** ${s.thermalLine}")
            appendLine("- **RF/Net/GNSS:** ${sanitizeRfNetForExport(s.rfNetLine, includeGps)}")
            appendLine("- **Sensors:** ${s.sensorLine}")
            appendLine()
        }
    }

    fun exportJson(snapshots: List<FieldSnapshot>, includeGps: Boolean = false): String {
        fun esc(s: String) = buildString(s.length + 8) {
            append('"')
            for (ch in s) {
                when (ch) {
                    '"' -> append("\\\"")
                    '\\' -> append("\\\\")
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    '\t' -> append("\\t")
                    else -> append(ch)
                }
            }
            append('"')
        }
        return snapshots.joinToString(separator = ",\n", prefix = "[\n", postfix = "\n]") { s ->
            val rfNet = sanitizeRfNetForExport(s.rfNetLine, includeGps)
            "  {\"id\":${s.id},\"timestamp\":${esc(s.timestampLabel)},\"note\":${esc(s.note)}," +
                "\"thermal\":${esc(s.thermalLine)},\"rfNet\":${esc(rfNet)},\"sensors\":${esc(s.sensorLine)}}"
        }
    }
}
