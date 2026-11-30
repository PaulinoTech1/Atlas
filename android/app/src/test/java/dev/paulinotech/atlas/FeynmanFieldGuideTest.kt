package dev.paulinotech.atlas

import dev.paulinotech.atlas.ui.AtlasToolGuide
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FeynmanFieldGuideTest {

    @Test
    fun everyAtlasToolGuideHasCompleteFirstPrinciplesDocumentation() {
        assertEquals(55, AtlasToolGuide.entries.size)
        AtlasToolGuide.entries.forEach { guide ->
            assertTrue("${guide.name} title blank", guide.title.length >= 6)
            assertTrue("${guide.name} domain blank", guide.domainTag.length >= 6)
            assertTrue("${guide.name} feynman picture too short", guide.feynmanPicture.length >= 120)
            assertTrue("${guide.name} pixelHardware too short", guide.pixelHardware.length >= 60)
            assertTrue("${guide.name} readingNumbers too short", guide.readingNumbers.length >= 50)
            assertTrue("${guide.name} defenseFieldUse too short", guide.defenseFieldUse.length >= 60)
        }
    }
}
