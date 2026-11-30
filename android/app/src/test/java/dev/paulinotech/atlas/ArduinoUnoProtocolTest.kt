package dev.paulinotech.atlas

import dev.paulinotech.atlas.acquisition.lab.ArduinoUnoProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

class ArduinoUnoProtocolTest {

    @Test
    fun parsesV1InfoAdcScopeDigFreqAndI2cRepliesCleanly() {
        val info = ArduinoUnoProtocol.parseInfo("INFO board=UNO_R3 mcu=ATmega328P fw=2.0.0 vcc_mv=4965 temp_c=31.4 uptime_ms=12345")!!
        assertEquals("2.0.0", info.fw)
        assertEquals(4965, info.vccMv)
        assertEquals(31.4f, info.tempC!!, 0.05f)

        val (vcc, adc) = ArduinoUnoProtocol.parseAdc("ADC vcc_mv=4965 A0=3310 A1=0 A2=4965 A3=1250 A4=2480 A5=500")!!
        assertEquals(4965, vcc)
        assertEquals(listOf(3310, 0, 4965, 1250, 2480, 500), adc)

        val scope = ArduinoUnoProtocol.parseScope("SCOPE ch=0 dt_us=112 vcc_mv=4965 samples=0,512,1023,512")!!
        assertEquals(0, scope.channel)
        assertEquals(112, scope.dtUs)

        val dig = ArduinoUnoProtocol.parseDig("DIG mask=0x2004 D2=1 D3=0 D13=1")!!
        assertTrue(dig[2] == true)
        assertFalse(dig[3] == true)
        assertTrue(dig[13] == true)

        val freq = ArduinoUnoProtocol.parseFreq("FREQ pin=D8 hz=1000.0 high_us=500 low_us=500 duty=50.0")!!
        assertEquals(1000.0f, freq.hz, 0.1f)

        val i2c = ArduinoUnoProtocol.parseI2c("I2C count=2 addrs=0x3C,0x76")!!
        assertEquals(2, i2c.size)
        assertTrue(i2c[0].knownChip.contains("SSD1306"))
        assertTrue(i2c[1].knownChip.contains("BME280"))
    }

    @Test
    fun parsesV2TurboScopeFftLogicCableBaudSpiAndEeprom() {
        // Synthetic 256-pt sine wave at bin 16 (3500 Hz @ 56000 Hz SR)
        val hex256 = (0 until 256).joinToString("") { i ->
            val v = (128.0 + 100.0 * sin(2.0 * PI * 16 * i / 256.0)).roundToInt().coerceIn(0, 255)
            "%02X".format(v)
        }
        val ts = ArduinoUnoProtocol.parseTurboScopeWithFft("TSCOPE ch=0 sr_hz=56000 vcc_mv=5000 count=256 hex=$hex256")!!
        assertEquals(56000, ts.sampleRateHz)
        assertEquals(64, ts.fftSpectrumNorm.size)
        assertEquals(3500f, ts.dominantHz, 250f)
        assertTrue("Expected ~3.9 Vpp, got ${ts.peakToPeakVolts}", ts.peakToPeakVolts > 3.5f)

        val logic = ArduinoUnoProtocol.parseLogic("LOGIC trig=1 dt_ns=1500 count=4 hex=0102033F")!!
        assertTrue(logic.triggered)
        assertEquals(listOf(0x01, 0x02, 0x03, 0x3F), logic.samples)

        val cable = ArduinoUnoProtocol.parseCable("CABLE gnd=D9 pairs=D2-D3,D4-D5")!!
        assertEquals(listOf("D9"), cable.groundedPins)
        assertEquals(listOf("D2-D3", "D4-D5"), cable.connectedPairs)

        val baud = ArduinoUnoProtocol.parseBaud("BAUD pin=D2 pulses=20 min_us=104 est=9600")!!
        assertEquals(9600L, baud.estimatedBaud)

        val spi = ArduinoUnoProtocol.parseSpiId("SPIID mfg=0xEF type=0x40 cap=0x18")!!
        assertTrue(spi.description.contains("Winbond"))
        assertTrue(spi.description.contains("16 MB"))

        assertEquals("DEADBEEF", ArduinoUnoProtocol.parseEeRead("EEREAD empty=0 bytes=4 hex=DEADBEEF"))
        assertEquals("", ArduinoUnoProtocol.parseEeRead("EEREAD empty=1 bytes=0 hex=NONE"))
    }
}
