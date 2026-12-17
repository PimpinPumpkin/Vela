package app.vela.core.inspect

import org.junit.Assert.assertEquals
import org.junit.Test

/** sp-foodworld3-1201: repairs found while re-checking the live feeds. */
class InspectRound3Test {
    private fun src() = GenericInspectionSource(InspectionAuthorities.all.first { it.id == "us-ma-boston" }, InspectionHttp { null })

    @Test fun aLettersAndDigitsWordIsAskedAlone() {
        assertEquals(listOf("5W"), src().nameWords("5W Bar"))
        assertEquals(listOf("O12"), src().nameWords("O12 Kitchen"))
    }

    @Test fun plainNamesStillAskTheTwoLongestWords() {
        assertEquals(listOf("TRULUCK", "STEAK"), src().nameWords("Truluck's Steak"))
    }
}
