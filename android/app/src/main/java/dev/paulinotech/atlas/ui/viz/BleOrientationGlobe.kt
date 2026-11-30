package dev.paulinotech.atlas.ui.viz

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import dev.paulinotech.atlas.acquisition.bluetooth.BleObservation
import dev.paulinotech.atlas.acquisition.bluetooth.BleSignalAnalysis
import dev.paulinotech.atlas.acquisition.bluetooth.BleSpatialAnalyzer
import dev.paulinotech.atlas.ui.TimeFormats
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

private data class CompassAxis(val posLabel: String, val negLabel: String, val x: Float, val y: Float, val z: Float, val color: Color)

/**
 * Compass-anchored 3D RF Signal Lobe & Orientation Globe.
 * Uses true forward phone aim vector in magnetic-North Y-Up world coordinates (X=East, Y=Up, Z=North),
 * median-per-sector outlier rejection, and outward RF lobe rendering so the strongest direction bulges toward the target.
 */
@Composable
fun BleOrientationGlobe(
    history: List<BleObservation>, scanning: Boolean, selectedAddress: String?, startedAtMillis: Long?,
    onSelectAddress: (String?) -> Unit
) {
    val current = remember(history, scanning, startedAtMillis) {
        if (scanning && startedAtMillis != null) history.filter { it.observedAtMillis >= startedAtMillis } else history
    }
    val session = current.firstOrNull()?.orientationSessionId
    val samples = remember(current, session) {
        current.asSequence().filter {
            session != null && it.orientationSessionId == session && it.phoneOrientation != null && it.rssiDbm != null
        }.take(512).toList()
    }
    if (samples.isEmpty()) {
        ChartCard("3D RF Orientation Lobe (Compass-Anchored)") {
            Text(if (scanning) "Waiting for paired compass orientation and BLE signal observations."
                 else "Start a BLE scan and slowly turn in a 360° circle to map the 3D signal lobe.",
                style = MaterialTheme.typography.bodySmall)
        }
        return
    }
    var yaw by remember(session) { mutableFloatStateOf(0.55f) }
    var pitch by remember(session) { mutableFloatStateOf(-0.42f) }
    var zoom by remember(session) { mutableFloatStateOf(1f) }
    var outwardLobe by rememberSaveable { mutableStateOf(true) }
    var displayMode by rememberSaveable { mutableStateOf("Hybrid") } // "Hybrid" | "Heatmap" | "Raw"
    var selectedEventId by remember(session) { mutableStateOf<String?>(null) }

    val projected = remember(samples, yaw, pitch, zoom, outwardLobe) {
        samples.mapNotNull {
            if (outwardLobe) OrientationGlobeMath.projectLobe(it, yaw, pitch, zoom)
            else OrientationGlobeMath.project(it, yaw, pitch, zoom)
        }
    }
    val activeAddress = selectedAddress?.takeIf { address -> samples.any { it.address == address } }
    val visiblePoints = remember(projected, activeAddress) {
        if (activeAddress == null) projected else projected.filter { it.event.address == activeAddress }
    }
    val addresses = remember(samples) { samples.map { it.address }.distinct() }
    val addressIndex = addresses.indexOf(activeAddress)
    val candidates = if (activeAddress == null) samples else samples.filter { it.address == activeAddress }
    val chosen = candidates.firstOrNull { it.eventId == selectedEventId } ?: candidates.firstOrNull()
    val chosenIndex = candidates.indexOfFirst { it.eventId == chosen?.eventId }
    val colors = MaterialTheme.colorScheme
    val analysis = remember(history, activeAddress) { BleSignalAnalysis.summarize(history, activeAddress) }
    val direction = remember(analysis) { BleSignalAnalysis.estimateDirection(analysis) }
    val spatial = remember(samples, activeAddress) { BleSpatialAnalyzer.analyze(samples, activeAddress) }
    val dark = colors.surface.luminance() < 0.5f

    val axes = listOf(
        CompassAxis("E", "W", 1f, 0f, 0f, colors.error),
        CompassAxis("UP", "DN", 0f, 1f, 0f, colors.tertiary),
        CompassAxis("N", "S", 0f, 0f, 1f, colors.primary)
    )
    val textMeasurer = rememberTextMeasurer()
    val tickStyle = MaterialTheme.typography.labelSmall.copy(color = colors.onSurface)
    val posLabels = remember(tickStyle, colors.error, colors.tertiary, colors.primary, textMeasurer) {
        axes.associate { it.posLabel to textMeasurer.measure(it.posLabel, tickStyle.copy(color = it.color)) }
    }
    val negLabels = remember(tickStyle, colors.onSurfaceVariant, textMeasurer) {
        axes.associate { it.negLabel to textMeasurer.measure(it.negLabel, tickStyle.copy(color = colors.onSurfaceVariant)) }
    }

    ChartCard("3D RF Orientation Lobe (Compass-Anchored)") {
        Text(
            if (activeAddress != null) "Isolated target: $activeAddress (${candidates.size} paired samples)"
            else "All observed addresses (${samples.size} paired samples · tap a dot or select a device to isolate)",
            style = MaterialTheme.typography.bodyMedium
        )

        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            FilterChip(selected = displayMode == "Hybrid", onClick = { displayMode = "Hybrid" }, label = { Text("Hybrid Heatmap") })
            FilterChip(selected = displayMode == "Heatmap", onClick = { displayMode = "Heatmap" }, label = { Text("3D Heatmap") })
            FilterChip(selected = displayMode == "Raw", onClick = { displayMode = "Raw" }, label = { Text("Raw Dots") })
            FilterChip(selected = outwardLobe, onClick = { outwardLobe = true }, label = { Text("Lobe (Strong = Out)") })
            FilterChip(selected = !outwardLobe, onClick = { outwardLobe = false }, label = { Text("Radar (Strong = In)") })
            if (selectedAddress != null) {
                OutlinedButton(onClick = { selectedEventId = null; onSelectAddress(null) }) { Text("Show all") }
            }
        }

        if (spatial != null) {
            Text(
                spatial.turnGuidance,
                style = MaterialTheme.typography.labelLarge,
                color = if (spatial.confidencePct >= 45) colors.primary else colors.onSurfaceVariant
            )
            LinearProgressIndicator(
                progress = { (spatial.confidencePct / 100f).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth()
            )
            Text(
                "3D Bayesian Lock: ${spatial.confidencePct}% · Cone ±${spatial.uncertaintyDeg}° · Peak ${spatial.peakRssiDbm} dBm · Est. ${spatial.distanceLabel} · MAD filtered: ${spatial.outliersRejected} · CPU ${spatial.solveMicros} µs",
                style = MaterialTheme.typography.labelSmall,
                color = colors.tertiary
            )
            if (spatial.multipathWarning && spatial.multipathNote != null) {
                Text(
                    spatial.multipathNote,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.error
                )
            }
        } else if (activeAddress != null && direction != null) {
            Text(
                direction.guidance,
                style = MaterialTheme.typography.labelLarge,
                color = if (direction.confident) colors.primary else colors.onSurfaceVariant
            )
            LinearProgressIndicator(
                progress = { (direction.sweptSectors / 12f).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth()
            )
            Text(
                "360° Sweep Coverage: ${direction.sweptSectors}/12 sectors · Peak ${direction.peakDbm} dBm · Null ${direction.nullDbm} dBm · Swing +${direction.swingDb} dB",
                style = MaterialTheme.typography.labelSmall,
                color = colors.onSurfaceVariant
            )
        } else if (activeAddress != null) {
            val strengths = candidates.mapNotNull { it.rssiDbm }
            Text(
                "Address ${addressIndex + 1}/${addresses.size} · Latest ${candidates.first().rssiDbm} dBm · " +
                    "Range ${strengths.minOrNull()} to ${strengths.maxOrNull()} dBm · Slowly rotate 360° to map lobe",
                style = MaterialTheme.typography.bodySmall
            )
        }

        if (activeAddress != null && addresses.size > 1) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { selectedEventId = null; onSelectAddress(addresses[addressIndex - 1]) },
                    enabled = addressIndex > 0) { Text("Previous address") }
                OutlinedButton(onClick = { selectedEventId = null; onSelectAddress(addresses[addressIndex + 1]) },
                    enabled = addressIndex in 0 until addresses.lastIndex) { Text("Next address") }
            }
        }

        Canvas(Modifier.fillMaxWidth().aspectRatio(1f)
            .testTag("ble-orientation-globe")
            .semantics {
                contentDescription = "3D compass-anchored RF orientation lobe, ${visiblePoints.size} visible of ${samples.size} paired BLE samples. " +
                    "East, North, Up world axes. Drag to orbit, pinch to zoom, tap a point to isolate its observed address."
                stateDescription = "View yaw ${(yaw * 180f / PI.toFloat()).roundToInt()} degrees, " +
                    "pitch ${(pitch * 180f / PI.toFloat()).roundToInt()} degrees, zoom ${"%.1f".format(zoom)} times"
            }
            .pointerInput(visiblePoints) {
                detectTapGestures { tap ->
                    val radius = minOf(size.width, size.height) * 0.43f
                    if (radius <= 0f) return@detectTapGestures
                    val x = (tap.x - size.width / 2f) / radius
                    val y = (tap.y - size.height / 2f) / radius
                    OrientationGlobeMath.hit(x, y, visiblePoints, 28.dp.toPx() / radius)?.event?.let {
                        selectedEventId = it.eventId
                        onSelectAddress(it.address)
                    }
                }
            }
            .pointerInput(session) {
                detectTransformGestures { _, pan, zoomChange, _ ->
                    yaw += pan.x / size.width * 3.2f
                    pitch = (pitch + pan.y / size.height * 3.2f).coerceIn(-1.4f, 1.4f)
                    zoom = (zoom * zoomChange).coerceIn(1f, 2.5f)
                }
            }) {
            val center = Offset(size.width / 2f, size.height / 2f)
            val radius = size.minDimension * 0.43f
            fun toScreen(rp: OrientationGlobeMath.ReferencePoint) = Offset(center.x + rp.x * radius, center.y + rp.y * radius)

            drawCircle(colors.surfaceVariant.copy(alpha = 0.24f), radius, center)
            // Draw 3D equatorial compass horizon ring (y = 0)
            val steps = 48
            var prevRing: Offset? = null
            for (i in 0..steps) {
                val a = (2.0 * PI * i / steps).toFloat()
                val pt = toScreen(OrientationGlobeMath.projectUnit(cos(a), 0f, sin(a), 1.0f, yaw, pitch, zoom))
                prevRing?.let { drawLine(colors.outlineVariant.copy(alpha = 0.65f), it, pt, strokeWidth = 1.5f) }
                prevRing = pt
            }
            // Inner reference shell
            for (rTick in listOf(0.45f, 0.72f)) {
                drawCircle(colors.outlineVariant.copy(alpha = 0.35f), radius * rTick * zoom, center, style = Stroke(1f))
            }

            // Draw Compass World Axes (E/W, UP/DN, N/S)
            for (axis in axes) {
                val neg = toScreen(OrientationGlobeMath.projectUnit(-axis.x, -axis.y, -axis.z, 1.0f, yaw, pitch, zoom))
                val pos = toScreen(OrientationGlobeMath.projectUnit(axis.x, axis.y, axis.z, 1.0f, yaw, pitch, zoom))
                drawLine(axis.color.copy(alpha = 0.28f), neg, center, strokeWidth = 2f)
                drawLine(axis.color, center, pos, strokeWidth = 2.6f)

                val pLbl = posLabels.getValue(axis.posLabel)
                drawText(pLbl, topLeft = Offset(
                    (pos.x + 4f).coerceIn(0f, (size.width - pLbl.size.width).coerceAtLeast(0f)),
                    (pos.y - pLbl.size.height / 2f).coerceIn(0f, (size.height - pLbl.size.height).coerceAtLeast(0f))
                ))
                val nLbl = negLabels.getValue(axis.negLabel)
                drawText(nLbl, topLeft = Offset(
                    (neg.x + 4f).coerceIn(0f, (size.width - nLbl.size.width).coerceAtLeast(0f)),
                    (neg.y - nLbl.size.height / 2f).coerceIn(0f, (size.height - nLbl.size.height).coerceAtLeast(0f))
                ))
            }

            // GPU-accelerated 256-point 3D Volumetric Bayesian Probability Heatmap (Hybrid or Heatmap mode)
            if (displayMode != "Raw" && spatial != null) {
                val hotCells = spatial.cells
                    .filter { it.likelihood >= 0.28f }
                    .map { cell ->
                        val shellR = if (outwardLobe) (0.76f + cell.likelihood * 0.28f) else (1.02f - cell.likelihood * 0.42f)
                        val rp = OrientationGlobeMath.projectUnit(cell.x, cell.y, cell.z, shellR, yaw, pitch, zoom)
                        cell to rp
                    }
                    .sortedBy { it.second.depth }

                for ((cell, rp) in hotCells) {
                    val pos = toScreen(rp)
                    val p = cell.likelihood
                    val depthFade = ((rp.depth + 1f) / 2f).coerceIn(0.2f, 1f)
                    val heatColor = Color(
                        red = (0.10f + 0.90f * p).coerceIn(0f, 1f),
                        green = (0.90f - 0.55f * abs(p - 0.52f)).coerceIn(0f, 1f),
                        blue = (0.98f - 0.92f * p).coerceIn(0f, 1f)
                    )
                    val blobR = (radius * (0.045f + p * 0.085f)) * (0.75f + 0.35f * depthFade)
                    drawCircle(heatColor.copy(alpha = (0.12f + p * 0.34f) * depthFade), blobR, pos)
                }

                // Draw 3D Angular Uncertainty Cone Ring around the solved peak bearing
                if (spatial.confidencePct >= 35) {
                    val px = spatial.peakX
                    val py = spatial.peakY
                    val pz = spatial.peakZ
                    // Orthonormal basis (u, v) perpendicular to peak vector
                    val refX = if (abs(py) < 0.9f) 0f else 1f
                    val refY = if (abs(py) < 0.9f) 1f else 0f
                    val refZ = 0f
                    var ux = py * refZ - pz * refY
                    var uy = pz * refX - px * refZ
                    var uz = px * refY - py * refX
                    val uLen = sqrt(ux * ux + uy * uy + uz * uz).coerceAtLeast(1e-5f)
                    ux /= uLen; uy /= uLen; uz /= uLen
                    val vx = py * uz - pz * uy
                    val vy = pz * ux - px * uz
                    val vz = px * uy - py * ux

                    val coneRad = (spatial.uncertaintyDeg.coerceIn(8, 60) * PI / 180.0).toFloat()
                    val cosA = cos(coneRad)
                    val sinA = sin(coneRad)
                    val coneSteps = 28
                    var prevCone: Offset? = null
                    for (s in 0..coneSteps) {
                        val phi = (2.0 * PI * s / coneSteps).toFloat()
                        val cp = cos(phi); val sp = sin(phi)
                        val cx = px * cosA + (ux * cp + vx * sp) * sinA
                        val cy = py * cosA + (uy * cp + vy * sp) * sinA
                        val cz = pz * cosA + (uz * cp + vz * sp) * sinA
                        val pt = toScreen(OrientationGlobeMath.projectUnit(cx, cy, cz, 1.0f, yaw, pitch, zoom))
                        prevCone?.let { drawLine(colors.tertiary.copy(alpha = 0.72f), it, pt, strokeWidth = 2.2f) }
                        prevCone = pt
                    }
                }
            }

            // Draw median sector rings + radial rays from center for isolated target in Raw / Hybrid mode
            if (activeAddress != null && displayMode != "Heatmap") {
                for (sector in analysis.sectors.filter { it.count >= 2 }) {
                    val rp = if (outwardLobe) OrientationGlobeMath.projectReferenceLobe(sector.x, sector.y, sector.z, sector.medianDbm, yaw, pitch, zoom)
                    else OrientationGlobeMath.projectReference(sector.x, sector.y, sector.z, sector.medianDbm, yaw, pitch, zoom)
                    val pos = toScreen(rp)
                    val strength = ((sector.medianDbm + 100f) / 70f).coerceIn(0f, 1f)
                    val lobeCol = Color(
                        red = (0.15f + 0.85f * strength).coerceIn(0f, 1f),
                        green = (0.85f - 0.45f * abs(strength - 0.55f)).coerceIn(0f, 1f),
                        blue = (0.95f - 0.85f * strength).coerceIn(0f, 1f)
                    )
                    drawLine(lobeCol.copy(alpha = 0.40f), center, pos, strokeWidth = 2.5f + strength * 3f, cap = StrokeCap.Round)
                    drawCircle(lobeCol.copy(alpha = 0.80f), 8f + strength * 8f, pos, style = Stroke(2.2f))
                }
            }

            // Draw individual paired BLE samples (omitted in pure Heatmap mode so volumetric cloud stays crystal-clear)
            if (displayMode != "Heatmap") {
                for (point in visiblePoints.sortedBy { it.depth }) {
                    val event = point.event
                    val position = Offset(center.x + point.x * radius, center.y + point.y * radius)
                    val strength = ((event.rssiDbm!! + 100f) / 70f).coerceIn(0f, 1f)
                    val depth = ((point.depth + 1f) / 2f).coerceIn(0f, 1f)
                    val color = if (activeAddress != null) {
                        Color(
                            red = (0.12f + 0.88f * strength).coerceIn(0f, 1f),
                            green = (0.85f - 0.45f * abs(strength - 0.55f)).coerceIn(0f, 1f),
                            blue = (0.95f - 0.85f * strength).coerceIn(0f, 1f)
                        )
                    } else seriesColor(event.address, dark)
                    val dotRadius = 4.5f + strength * 5.5f
                    drawCircle(color.copy(alpha = 0.35f + depth * 0.6f), dotRadius, position)
                    if (event.eventId == chosen?.eventId) drawCircle(colors.onSurface, dotRadius + 4.5f, position, style = Stroke(2f))
                }
            }

            // Draw glowing 3D Peak Bearing Arrow from Bayesian Spatial Analyzer (or fallback direction estimator)
            if (spatial != null && spatial.confidencePct >= 45) {
                val tip = toScreen(
                    OrientationGlobeMath.projectUnit(spatial.peakX, spatial.peakY, spatial.peakZ, 1.04f, yaw, pitch, zoom)
                )
                drawLine(colors.tertiary, center, tip, strokeWidth = 4.5.dp.toPx(), cap = StrokeCap.Round)
                drawCircle(colors.tertiary, 7.dp.toPx(), tip)
                drawCircle(colors.onSurface, 11.dp.toPx(), tip, style = Stroke(2.dp.toPx()))
            } else if (activeAddress != null && direction != null && direction.confident) {
                val tip = toScreen(
                    OrientationGlobeMath.projectUnit(direction.dirX, direction.dirY, direction.dirZ, 1.02f, yaw, pitch, zoom)
                )
                drawLine(colors.tertiary, center, tip, strokeWidth = 5.dp.toPx(), cap = StrokeCap.Round)
                drawCircle(colors.tertiary, 7.dp.toPx(), tip)
            }
        }

        Text(
            if (outwardLobe) "Compass-anchored 3D RF Lobe (N/E/S/W/UP). Stronger signal bulges OUTWARD in warmer yellow/red tones. Hold phone near your chest and slowly turn 360° so your torso shadows the opposite side."
            else "Radar Shell mode: stronger signal pulls toward center. Drag to orbit, pinch to zoom, tap any dot to isolate.",
            style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant
        )

        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { selectedEventId = candidates[chosenIndex + 1].eventId },
                enabled = chosenIndex >= 0 && chosenIndex < candidates.lastIndex) { Text("Older point") }
            OutlinedButton(onClick = { selectedEventId = candidates[chosenIndex - 1].eventId },
                enabled = chosenIndex > 0) { Text("Newer point") }
            OutlinedButton(onClick = { yaw = 0.55f; pitch = -0.42f; zoom = 1f }) { Text("Reset view") }
        }
        if (chosen != null) {
            Text("Selected point ${chosenIndex + 1}/${candidates.size}: ${chosen.rssiDbm} dBm · " +
                "${chosen.advertisement.name?.takeIf { it.isNotBlank() } ?: chosen.address} · ${TimeFormats.dateTime(chosen.observedAtMillis)}",
                style = MaterialTheme.typography.bodyMedium)
        }
    }
}
