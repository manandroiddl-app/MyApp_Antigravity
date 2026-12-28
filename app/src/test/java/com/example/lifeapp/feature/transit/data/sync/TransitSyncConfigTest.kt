package com.example.lifeapp.feature.transit.data.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TransitSyncConfigTest {

    @Test
    fun `round 1 config enables KMB only`() {
        assertEquals(listOf("KMB"), TransitSyncConfig.enabledOperators)
    }

    @Test
    fun `operator catalog seeds all 9 operators and flags enabled subset`() {
        val seeded = TransitOperatorCatalog.seedOperators(
            enabledOperators = setOf("KMB"),
            updatedAt = 12345L
        )
        assertEquals(9, seeded.size)
        assertTrue(seeded.first { it.operatorCode == "KMB" }.enabled)
        assertFalse(seeded.first { it.operatorCode == "CTB" }.enabled)
        assertFalse(seeded.first { it.operatorCode == "SUNFERRY" }.enabled)
    }
}
