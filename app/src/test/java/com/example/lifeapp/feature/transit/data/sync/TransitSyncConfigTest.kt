package com.example.lifeapp.feature.transit.data.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TransitSyncConfigTest {

    @Test
    fun `round 4 config enables KMB, CTB, NLB, and GMB`() {
        assertEquals(listOf("KMB", "CTB", "NLB", "GMB"), TransitSyncConfig.enabledOperators)
    }

    @Test
    fun `operator catalog seeds all 9 operators and flags enabled subset`() {
        val seeded = TransitOperatorCatalog.seedOperators(
            enabledOperators = setOf("KMB", "CTB", "NLB", "GMB"),
            updatedAt = 12345L
        )
        assertEquals(9, seeded.size)
        assertTrue(seeded.first { it.operatorCode == "KMB" }.enabled)
        assertTrue(seeded.first { it.operatorCode == "CTB" }.enabled)
        assertTrue(seeded.first { it.operatorCode == "NLB" }.enabled)
        assertTrue(seeded.first { it.operatorCode == "GMB" }.enabled)
        assertFalse(seeded.first { it.operatorCode == "SUNFERRY" }.enabled)
    }
}
