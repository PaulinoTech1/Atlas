package dev.paulinotech.atlas

import android.hardware.usb.UsbManager
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import dev.paulinotech.atlas.acquisition.lab.ArduinoUnoBridge
import dev.paulinotech.atlas.acquisition.lab.ArduinoUnoProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.regex.Pattern

/**
 * Physical check for the Arduino Uno R3 expansion attached to the Pixel over USB-C OTG.
 *
 * Opt in with `-e atlas.arduinoHardware true`. Use wireless ADB, because the phone's USB-C port
 * is occupied by the OTG adapter. The board must be running `android/firmware/atlas_uno_r3`.
 *
 * Only read-only commands are sent (PING, INFO, ADC, DIG). Nothing drives a pin, writes EEPROM
 * or sounds the buzzer, so the check is safe with any circuit attached to the headers.
 */
@RunWith(AndroidJUnit4::class)
class ArduinoUnoPhysicalInstrumentedTest {

    @Test
    fun unoAnswersReadOnlyProtocolOverOtg() {
        assumeTrue(
            "Opt in with atlas.arduinoHardware=true",
            InstrumentationRegistry.getArguments().getString("atlas.arduinoHardware") == "true"
        )
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val bridge = ArduinoUnoBridge(app)

        val uno = bridge.scanDevices().firstOrNull { it.recognizedAs.startsWith("Arduino Uno R3") }
        assertNotNull("No Arduino Uno R3 (VID 2341/2A03) found on USB-C OTG. Attach the board and retry.", uno)
        uno!!
        assertTrue("Uno exposes no CDC-ACM bulk endpoints", uno.serialCapable)

        if (!uno.hasPermission) grantUsbPermission(bridge, uno.deviceName)

        try {
            val connected = bridge.connect(uno.deviceName)
            assertTrue("Connect failed: ${connected.exceptionOrNull()?.message}", connected.isSuccess)
            val message = connected.getOrThrow()
            assertTrue("No PONG from Atlas firmware. Flash android/firmware/atlas_uno_r3 first. Got: $message",
                message.contains("PONG ATLAS-UNO-R3"))
            assertTrue("Board did not identify as an official Uno", bridge.lastConnectedTrustBadge.startsWith("Verified"))

            val pingTimes = (1..5).map {
                val start = System.nanoTime()
                val pong = bridge.sendAndReadLine("PING", timeoutMs = 1_500)
                assertEquals("PONG ATLAS-UNO-R3 v2.0", pong?.trim())
                (System.nanoTime() - start) / 1_000_000.0
            }

            val info = ArduinoUnoProtocol.parseInfo(bridge.sendAndReadLine("INFO").orEmpty())
            assertNotNull("INFO reply missing or malformed", info)
            assertEquals("2.0.0", info!!.fw)
            assertEquals("ATmega328P", info.mcu)
            val vcc = info.vccMv
            assertNotNull("INFO has no vcc_mv", vcc)
            // The bandgap reference is accurate to about ±10 %, so bound the 5 V rail loosely.
            assertTrue("Supply ${vcc} mV is outside 4300..5600 mV: check the OTG adapter and cable", vcc!! in 4300..5600)

            val adc = ArduinoUnoProtocol.parseAdc(bridge.sendAndReadLine("ADC").orEmpty())
            assertNotNull("ADC reply missing or malformed", adc)
            val (adcVcc, channels) = adc!!
            assertEquals(6, channels.size)
            channels.forEachIndexed { ch, mv ->
                assertTrue("A$ch=$mv mV is outside 0..${(adcVcc ?: vcc) + 50}", mv in 0..((adcVcc ?: vcc) + 50))
            }

            val dig = ArduinoUnoProtocol.parseDig(bridge.sendAndReadLine("DIG").orEmpty())
            assertNotNull("DIG reply missing or malformed", dig)
            assertEquals("DIG must report D2..D13", (2..13).toList(), dig!!.keys.toList())

            Log.i(
                "AtlasArduinoHW",
                "uno=${uno.vidPid} fw=${info.fw} vcc_mv=$vcc temp_c=${info.tempC} " +
                    "ping_ms_median=${pingTimes.sorted()[pingTimes.size / 2]} adc_mv=$channels " +
                    "dig_high=${dig.filterValues { it }.keys}"
            )
        } finally {
            bridge.disconnect()
        }
    }

    /** Requests USB access and accepts the system dialog, then waits for Android to record the grant. */
    private fun grantUsbPermission(bridge: ArduinoUnoBridge, deviceName: String) {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val usb = app.getSystemService(UsbManager::class.java)
        assertTrue("UsbManager rejected the permission request", bridge.requestPermission(deviceName))
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        val accept = device.wait(Until.findObject(By.text(Pattern.compile("(?i)^(OK|Allow)$"))), 10_000)
        accept?.click()
        val deadline = System.currentTimeMillis() + 15_000
        while (System.currentTimeMillis() < deadline) {
            val dev = usb.deviceList[deviceName]
            if (dev != null && usb.hasPermission(dev)) return
            Thread.sleep(250)
        }
        throw AssertionError("USB permission for the Uno was not granted within 25 s")
    }
}
