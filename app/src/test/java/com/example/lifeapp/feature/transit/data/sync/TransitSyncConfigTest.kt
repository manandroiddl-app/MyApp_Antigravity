package com.example.lifeapp.feature.transit.data.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TransitSyncConfigTest {

    @Test
    fun `round 5 config enables KMB, CTB, NLB, GMB, and MTRB`() {
        assertEquals(listOf("KMB", "CTB", "NLB", "GMB", "MTRB"), TransitSyncConfig.enabledOperators)
    }

    @Test
    fun `operator catalog seeds all 9 operators and flags enabled subset`() {
        val seeded = TransitOperatorCatalog.seedOperators(
            enabledOperators = setOf("KMB", "CTB", "NLB", "GMB", "MTRB"),
            updatedAt = 12345L
        )
        assertEquals(9, seeded.size)
        assertTrue(seeded.first { it.operatorCode == "KMB" }.enabled)
        assertTrue(seeded.first { it.operatorCode == "CTB" }.enabled)
        assertTrue(seeded.first { it.operatorCode == "NLB" }.enabled)
        assertTrue(seeded.first { it.operatorCode == "GMB" }.enabled)
        assertTrue(seeded.first { it.operatorCode == "MTRB" }.enabled)
        assertFalse(seeded.first { it.operatorCode == "SUNFERRY" }.enabled)
    }
}
