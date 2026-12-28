package app.vela.ui.map

import app.vela.ui.place.stopLetter
import org.junit.Assert.assertEquals
import org.junit.Test

/** A stop's pin and its row in the editor carry one mark. */
class StopPinMarkTest {
    @Test fun thePinOfAStopCarriesTheLetterOfItsRow() {
        // The pins count the stops from 1, as the rows do below the start.
        assertEquals(listOf("A", "B", "C"), (1..3).map(PoiIcons::stopPinMark))
        assertEquals((1..3).map(::stopLetter), (1..3).map(PoiIcons::stopPinMark))
    }
}
