package com.example.lifeapp.feature.transit.data.sync.util

import org.junit.Assert.assertEquals
import org.junit.Test

class CsvParserTest {

    @Test
    fun `parse strips BOM, skips blank lines, and handles quoted commas`() {
        val csv = "\uFEFF\"Line Code\",\"Chinese Name\",\"English Name\",Sequence\r\n" +
            "\r\n" +
            "\"AEL\",\"香港\",\"Hong Kong, Central\",1.00\r\n" +
            "\"\",,,\n" +
            "\"TKL\",\"將軍澳\",\"Tseung Kwan O\",2.00\n"

        val rows = CsvParser.parse(csv)
        assertEquals(3, rows.size)
        assertEquals(listOf("Line Code", "Chinese Name", "English Name", "Sequence"), rows[0])
        assertEquals(listOf("AEL", "香港", "Hong Kong, Central", "1.00"), rows[1])
        assertEquals(listOf("TKL", "將軍澳", "Tseung Kwan O", "2.00"), rows[2])
    }
}
