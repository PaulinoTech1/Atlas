package dev.paulinotech.atlas.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import dev.paulinotech.atlas.acquisition.bluetooth.Advertisement
import dev.paulinotech.atlas.acquisition.bluetooth.BleObservation
import dev.paulinotech.atlas.acquisition.bluetooth.PhoneOrientation
import dev.paulinotech.atlas.ui.theme.AtlasTheme
import dev.paulinotech.atlas.ui.viz.BleOrientationGlobe
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.Locale
import java.util.TimeZone

/**
 * Screenshot tests for reusable components, rendered on the JVM with Robolectric native graphics.
 *
 * `./gradlew :app:recordRoborazziDebug` writes the reference images to src/test/screenshots/.
 * `./gradlew :app:verifyRoborazziDebug` fails when a component's rendering changes by more than
 * the threshold below. The threshold tolerates anti-aliasing differences between operating systems.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w411dp-h891dp-xxhdpi")
class ComponentScreenshotTest {
    @get:Rule val compose = createComposeRule()

    private val options = RoborazziOptions(
        compareOptions = RoborazziOptions.CompareOptions(changeThreshold = 0.01f)
    )

    /** Dates and numbers render the same on every machine and CI runner. */
    @Before
    fun fixLocaleAndTimeZone() {
        Locale.setDefault(Locale.US)
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
    }

    private fun snapshot(name: String, dark: Boolean = true, content: @Composable () -> Unit) {
        compose.setContent {
            AtlasTheme(darkTheme = dark) {
                Surface { Box(Modifier.padding(12.dp)) { content() } }
            }
        }
        compose.onRoot().captureRoboImage("src/test/screenshots/$name.png", roborazziOptions = options)
    }

    @Test
    fun diagnosticNotice() = snapshot("diagnostic_notice") {
        DiagnosticNotice(
            area = "Bluetooth",
            message = "Permission required. Grant Nearby devices access to start a scan."
        )
    }

    @Test
    fun radioControlCardIdle() = snapshot("radio_control_card_idle") {
        RadioControlCard(
            active = false,
            activity = "Bluetooth idle. Nothing is collected until you start a BLE scan.",
            startedAtMillis = null,
            limitMillis = 10_000,
            counts = "296 observations this session",
            notice = "",
            unsaved = UnsavedCue(count = 296, busy = false, available = true),
            onSave = {},
            summary = { Text("Bluetooth LE · Ready") },
            actions = { Button(onClick = {}) { Text("Start BLE scan") } }
        )
    }

    @Test
    fun radioControlCardLight() = snapshot("radio_control_card_light", dark = false) {
        RadioControlCard(
            active = false,
            activity = "Wi-Fi idle. Start a survey, device discovery, or TCP host check to collect data.",
            startedAtMillis = null,
            limitMillis = 60_000,
            counts = "0 access points",
            notice = "",
            unsaved = UnsavedCue(count = 0, busy = false, available = true),
            onSave = {},
            summary = { Text("Wi-Fi · Ready") },
            actions = { Button(onClick = {}) { Text("Start Wi-Fi survey") } }
        )
    }

    @Test
    fun clearHistoryControl() = snapshot("clear_history_control") {
        ClearHistoryControl(
            actionLabel = "Clear BLE history",
            hasHistory = true,
            active = false,
            unsaved = UnsavedCue(count = 3, busy = false, available = true),
            onClear = {}
        )
    }

    @Test
    fun bleOrientationGlobe() = snapshot("ble_orientation_globe") {
        val samples = listOf(
            sample("a1", "AA", -48, 1f, 0f, 0f, 4L),
            sample("a2", "AA", -55, 0.7f, 0.7f, 0f, 3L),
            sample("b1", "BB", -71, -1f, 0f, 0f, 2L),
            sample("c1", "CC", -83, 0f, -0.7f, 0.7f, 1L)
        )
        BleOrientationGlobe(samples, false, null, null) {}
    }

    private fun sample(id: String, address: String, rssi: Int, x: Float, y: Float, z: Float, at: Long) =
        BleObservation(
            id, address, at, at, null, rssi, true, Advertisement(name = "Fixture $address"),
            phoneOrientation = PhoneOrientation(x, y, z, at), orientationSessionId = "fixture"
        )
}
