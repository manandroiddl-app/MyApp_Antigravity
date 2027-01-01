package com.example.lifeapp.feature.transit.data.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TransitSyncConfigTest {

    @Test
    fun `round 9 config enables all 9 operators including HKKF and SUNFERRY`() {
        assertEquals(
            listOf("KMB", "CTB", "NLB", "GMB", "MTRB", "MTR", "LRT", "HKKF", "SUNFERRY"),
            TransitSyncConfig.enabledOperators
        )
    }

    @Test
    fun `operator catalog seeds all 9 operators and flags enabled subset`() {
        val seeded = TransitOperatorCatalog.seedOperators(
            enabledOperators = setOf("KMB", "CTB", "NLB", "GMB", "MTRB", "MTR", "LRT", "HKKF", "SUNFERRY"),
            updatedAt = 12345L
        )
        assertEquals(9, seeded.size)
        assertTrue(seeded.all { it.enabled })

        val partial = TransitOperatorCatalog.seedOperators(
            enabledOperators = setOf("KMB"),
            updatedAt = 12345L
        )
        assertTrue(partial.first { it.operatorCode == "KMB" }.enabled)
        assertFalse(partial.first { it.operatorCode == "SUNFERRY" }.enabled)
    }
}
