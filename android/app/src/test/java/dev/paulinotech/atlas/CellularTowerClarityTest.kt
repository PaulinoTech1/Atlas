package dev.paulinotech.atlas

import dev.paulinotech.atlas.acquisition.cellular.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CellularTowerClarityTest {

    @Test
    fun timingAdvanceComputesPhysicalDistanceOn5gNrAndLte() {
        val nrDist = CellularBandDecoder.estimateDistanceFromTa(30, isMicros = true)!!
        assertTrue("Expected ~4.50 km for 30 us NR TA, got $nrDist", nrDist.contains("4.50 km"))
        assertTrue(nrDist.contains("30 µs"))

        val lteDist = CellularBandDecoder.estimateDistanceFromTa(10, isMicros = false)!!
        assertTrue("Expected ~781 m for LTE TA=10, got $lteDist", lteDist.contains("781 m"))
    }

    @Test
    fun carrierAggregationBandwidthsSummarizeTotalMhzAndCcCount() {
        val summary = CellularBandDecoder.formatCaBandwidths(listOf(60000, 10000, 100000, 10000))!!
        assertTrue(summary.contains("4CC Carrier Aggregation"))
        assertTrue(summary.contains("180 MHz"))
        assertTrue(summary.contains("60 + 10 + 100 + 10 MHz"))
    }

    @Test
    fun modemReportedBandsOperatorAndCellMapperUrlDecodeCleanly() {
        val row = CellRecord(
            rat = "NR", registered = true, connectionStatus = 1,
            cellId = (44444L shl 14) or 2L, pci = 118, areaCode = 5020, channel = 653952,
            mcc = "311", mnc = "480",
            metrics = listOf(CellularMetric("NR SS-RSRP", -98, "dBm")),
            sourceElapsedMillis = 1000L,
            operatorLong = "Verizon Wireless",
            reportedBands = listOf(77),
            timingAdvance = 30,
            timingAdvanceIsMicros = true
        )
        val dec = CellularBandDecoder.decode(row)
        assertTrue(dec.bandLabel.contains("n77"))
        assertEquals("Verizon Wireless", dec.carrierName)
        assertNotNull(dec.distanceEstimate)
        assertTrue(dec.rolePlainEnglish.contains("Primary Serving"))
        assertEquals("https://www.cellmapper.net/map?MCC=311&MNC=480&type=NR", dec.cellMapperUrl)
    }

    @Test
    fun cqiDecoderMaps3gppTable2To256QamAndTable1To64Qam() {
        val nr256 = CellularIntelligenceEngine.decodeCqi(13, tableIndex = 2)!!
        assertEquals("256-QAM", nr256.modulation)
        assertTrue(nr256.spectralEfficiency.contains("6.23"))
        assertTrue(nr256.summary.contains("256-QAM"))

        val qpsk = CellularIntelligenceEngine.decodeCqi(2, tableIndex = 1)!!
        assertEquals("QPSK", qpsk.modulation)

        assertNull(CellularIntelligenceEngine.decodeCqi(0, tableIndex = 2))
        assertNull(CellularIntelligenceEngine.decodeCqi(16, tableIndex = 2))
    }

    @Test
    fun handoffDetectorTracksInitialAnchorAndBandSwitch() {
        val n2 = CellRecord(
            rat = "NR", registered = true, connectionStatus = 1,
            cellId = 100L shl 14, pci = 12, areaCode = 500, channel = 394090,
            mcc = "311", mnc = "480", metrics = listOf(CellularMetric("NR SS-RSRP", -104, "dBm")),
            sourceElapsedMillis = 1000L, reportedBands = listOf(2)
        )
        val n77 = n2.copy(pci = 45, channel = 653952, reportedBands = listOf(77))

        val anchor = CellularIntelligenceEngine.detectHandoff(null, n2, 1000L)!!
        assertTrue(anchor.summary.contains("Anchored on NR"))

        // Identical serving cell should not fire a duplicate handoff
        assertNull(CellularIntelligenceEngine.detectHandoff(n2, n2, 2000L))

        val switch = CellularIntelligenceEngine.detectHandoff(n2, n77, 3000L)!!
        assertTrue("Expected Band switch, got ${switch.summary}", switch.summary.contains("Band"))
        assertTrue("Expected PCI switch, got ${switch.summary}", switch.summary.contains("PCI 12 → 45"))
    }

    @Test
    fun securityAnalyzerFlagsLegacyDowngradeIsolatedStrongCellAndClean5g() {
        val cleanNr = CellRecord(
            rat = "NR", registered = true, connectionStatus = 1,
            cellId = 100L shl 14, pci = 12, areaCode = 500, channel = 394090,
            mcc = "311", mnc = "480", metrics = listOf(CellularMetric("NR SS-RSRP", -100, "dBm")),
            sourceElapsedMillis = 1000L, reportedBands = listOf(2)
        )
        val neighbor = cleanNr.copy(registered = false, connectionStatus = 0, pci = 15)
        val cleanBatch = CellBatch("b1", listOf(cleanNr, neighbor), 2, 1, CellDelivery.CALLBACK, 1000, 1000, 0, "test")
        val cleanFindings = CellularIntelligenceEngine.analyzeSecurity(cleanBatch, listOf(cleanBatch), null, null, emptyList())
        assertEquals(SecuritySeverity.INFO, cleanFindings.first().severity)
        assertTrue(cleanFindings.first().title.contains("Clean"))

        val isolatedGsm = CellRecord(
            rat = "GSM", registered = true, connectionStatus = 1,
            cellId = 999L, pci = null, areaCode = 123, channel = 50,
            mcc = "311", mnc = "480", metrics = listOf(CellularMetric("Reported signal", -65, "dBm")),
            sourceElapsedMillis = 2000L
        )
        val gsmBatch = CellBatch("b2", listOf(isolatedGsm), 1, 1, CellDelivery.CALLBACK, 2000, 2000, 0, "test")
        val gsmFindings = CellularIntelligenceEngine.analyzeSecurity(gsmBatch, listOf(gsmBatch), null, null, emptyList())
        assertTrue("Expected WARNING for GSM downgrade", gsmFindings.any { it.severity == SecuritySeverity.WARNING && it.title.contains("Legacy GSM") })
    }
}
