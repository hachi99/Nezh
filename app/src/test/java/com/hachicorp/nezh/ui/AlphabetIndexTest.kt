package com.hachicorp.nezh.ui

import com.hachicorp.nezh.library.TrackSection
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AlphabetIndexTest {

    @Test
    fun indexHasTheLettersThenTheOtherSection() {
        assertEquals(27, IndexLabels.size)
        assertEquals("A", IndexLabels.first())
        assertEquals("Z", IndexLabels[25])
        assertEquals(TrackSection.OTHER, IndexLabels.last())
    }

    @Test
    fun headerPositionsCountTheHeadersBeforeEachSection() {
        // List: [A] a a a [C] c [#] x x  -> A at 0, C at 4, # at 6.
        val sections = listOf(TrackSection("A", 0, 3), TrackSection("C", 3, 1), TrackSection("#", 4, 2))
        assertEquals(mapOf("A" to 0, "C" to 4, "#" to 6), sectionHeaderPositions(sections))
        assertEquals(emptyMap<String, Int>(), sectionHeaderPositions(emptyList()))
    }

    @Test
    fun headerPositionsCountTheRowsBeforeTheFirstSection() {
        // List: (Aleatorio) [A] a a a [C] c [#] x x  -> A at 1, C at 5, # at 7.
        val sections = listOf(TrackSection("A", 0, 3), TrackSection("C", 3, 1), TrackSection("#", 4, 2))
        assertEquals(mapOf("A" to 1, "C" to 5, "#" to 7), sectionHeaderPositions(sections, leadingRows = 1))
    }

    @Test
    fun letterUnderTheFingerIsEvenlySpacedAndClamped() {
        val height = 2700 // 100 px per letter
        assertEquals("A", indexLabelAt(0f, height))
        assertEquals("A", indexLabelAt(99f, height))
        assertEquals("B", indexLabelAt(100f, height))
        assertEquals("O", indexLabelAt(1450f, height))
        assertEquals("Z", indexLabelAt(2550f, height))
        assertEquals("#", indexLabelAt(2650f, height))
        // A finger that slides past either end stays on the first / last letter.
        assertEquals("A", indexLabelAt(-300f, height))
        assertEquals("#", indexLabelAt(5000f, height))
        assertEquals("A", indexLabelAt(10f, 0))
    }

    /** Legible letters (at least 10 dp each, at 0.75 of their slot) need 360 dp for the 27. */
    @Test
    fun theIndexFitsOnlyWhereItsLettersAreLegible() {
        assertTrue("a list in portrait", alphabetIndexFits(500.dp))
        assertTrue("just enough", alphabetIndexFits(360.dp))
        assertFalse("just short", alphabetIndexFits(359.dp))
        assertFalse("a phone in landscape", alphabetIndexFits(220.dp))
    }
}
