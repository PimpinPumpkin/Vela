package app.vela.ui.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A layer tile's label never breaks inside a word. */
class LayerLabelTest {
    @Test fun oneWordHasOneLineAndShrinksInstead() {
        assertEquals(1, labelLines("Topographic"))
        assertEquals(2, labelLines("Transit lines"))
    }

    @Test fun aBreakInsideAWordIsSeen() {
        assertTrue(splitsWord(listOf(8, 11), "Topographic"))
        assertFalse(splitsWord(listOf(8, 13), "Transit lines"))
        assertFalse(splitsWord(listOf(11), "Topographic"))
    }
}
