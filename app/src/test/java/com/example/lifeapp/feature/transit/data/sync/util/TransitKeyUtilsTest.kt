package com.example.lifeapp.feature.transit.data.sync.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TransitKeyUtilsTest {

    @Test
    fun `buildSearchKey trims and uppercases route number`() {
        assertEquals("74B", TransitKeyUtils.buildSearchKey(" 74b "))
        assertEquals("K66", TransitKeyUtils.buildSearchKey("k66"))
        assertEquals("EAL", TransitKeyUtils.buildSearchKey("eal"))
    }

    @Test
    fun `buildSortKey sorts numeric routes naturally`() {
        val raw = listOf("10", "2", "74B", "100", "1A", "K66", "K2")
        val sorted = raw.sortedBy { TransitKeyUtils.buildSortKey(it) }
        assertEquals(listOf("1A", "2", "10", "74B", "100", "K2", "K66"), sorted)
    }

    @Test
    fun `buildSortKey keeps non-numeric line codes intact`() {
        assertEquals("EAL", TransitKeyUtils.buildSortKey("eal"))
        assertTrue(TransitKeyUtils.buildSortKey("2") < TransitKeyUtils.buildSortKey("10"))
    }
}
