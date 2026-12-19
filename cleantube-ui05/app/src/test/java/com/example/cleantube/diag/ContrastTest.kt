package com.example.cleantube.diag

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ContrastTest {
    private val white = 0xFFFFFFFF.toInt()
    private val black = 0xFF000000.toInt()

    @Test
    fun blackOnWhiteIsTwentyOne() {
        assertEquals(21.0, Contrast.ratio(black, white), 0.001)
    }

    @Test
    fun aColourAgainstItselfIsOne() {
        assertEquals(1.0, Contrast.ratio(0xFF336699.toInt(), 0xFF336699.toInt()), 0.0001)
    }

    @Test
    fun theOrderOfTheTwoColoursDoesNotMatter() {
        val text = 0xFF171A21.toInt()
        val page = 0xFFF5F6F8.toInt()
        assertEquals(Contrast.ratio(text, page), Contrast.ratio(page, text), 0.0)
    }

    @Test
    fun theLightestGreyThatPassesOnWhiteIsJustAboveFourAndAHalf() {
        assertTrue(Contrast.ratio(0xFF767676.toInt(), white) >= 4.5)
        assertTrue(Contrast.ratio(0xFF777777.toInt(), white) < 4.5)
    }

    @Test
    fun transparencyIsIgnored() {
        assertEquals(Contrast.ratio(black, white), Contrast.ratio(0x00000000, 0x00FFFFFF), 0.0001)
    }
}
