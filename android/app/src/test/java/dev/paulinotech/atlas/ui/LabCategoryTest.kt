package dev.paulinotech.atlas.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LabCategoryTest {
    private val experimental = setOf(LabCategory.THERMAL, LabCategory.GENERATORS, LabCategory.SILICON)

    @Test
    fun experimentalGroupsAreHiddenByDefault() {
        val visible = LabCategory.visible(showExperimental = false)
        assertTrue(visible.none { it in experimental })
        assertEquals(LabCategory.entries.size - experimental.size, visible.size)
        assertEquals(experimental, LabCategory.entries.filter { it.experimental }.toSet())
    }

    @Test
    fun turningExperimentalOnShowsEveryGroup() {
        assertEquals(LabCategory.entries, LabCategory.visible(showExperimental = true))
    }

    @Test
    fun hiddenSelectionFallsBackToAll() {
        assertEquals(LabCategory.ALL, LabCategory.resolve("Generators", showExperimental = false))
        assertEquals(LabCategory.GENERATORS, LabCategory.resolve("Generators", showExperimental = true))
        assertEquals(LabCategory.ALL, LabCategory.resolve("No such group", showExperimental = true))
    }

    @Test
    fun allFilterNeverListsExperimentalToolsWhileTheyAreOff() {
        experimental.forEach { cat ->
            assertFalse(LabCategory.shows(LabCategory.ALL, cat, showExperimental = false))
            assertTrue(LabCategory.shows(LabCategory.ALL, cat, showExperimental = true))
        }
        assertTrue(LabCategory.shows(LabCategory.ALL, LabCategory.NET_OPS, showExperimental = false))
        assertFalse(LabCategory.shows(LabCategory.NET_OPS, LabCategory.SENSORS, showExperimental = true))
    }
}
