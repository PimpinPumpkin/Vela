package app.vela.ui.place

import app.vela.core.model.TransitLine
import app.vela.core.model.TransitMode
import app.vela.core.model.TransitStep
import org.junit.Assert.assertEquals
import org.junit.Test

class TransitChainRuleTest {
    private fun walk(min: String) = TransitStep(mode = TransitMode.WALK, durationText = min)
    private fun ride(name: String, mode: TransitMode = TransitMode.BUS) =
        TransitStep(mode = mode, durationText = "10 min", line = TransitLine(name, mode))

    private fun shape(legs: List<TransitStep>) = chainLegs(legs).joinToString(" ") { it.line?.name ?: "W" + walkMinutes(it.durationText!!) }

    @Test fun shortWalksAtChangesAndAtTheEndAreLeftOut() {
        // A San Francisco trip with three rides, a 1 and a 2 minute walk at the changes and a 1 minute walk at the end.
        val legs = listOf(walk("7 min"), ride("102"), walk("1 min"), ride("201", TransitMode.TRAIN), walk("2 min"), ride("3"), walk("1 min"))
        assertEquals("W7 102 201 3", shape(legs))
    }

    @Test fun longerWalksStayAnywhere() {
        val legs = listOf(walk("14 min"), ride("78"), walk("6 min"), ride("201", TransitMode.TRAIN), walk("6 min"))
        assertEquals("W14 78 W6 201 W6", shape(legs))
    }

    @Test fun theThresholdIsThreeMinutes() {
        assertEquals("102 201", shape(listOf(ride("102"), walk("2 min"), ride("201"))))
        assertEquals("102 W3 201", shape(listOf(ride("102"), walk("3 min"), ride("201"))))
    }

    @Test fun aWalkOnlyTripKeepsItsWalk() {
        assertEquals("W1", shape(listOf(walk("1 min"))))
        assertEquals("W19", shape(listOf(walk("19 min"))))
    }

    @Test fun aWalkOfUnreadableLengthBetweenRidesStays() {
        assertEquals(3, chainLegs(listOf(ride("1"), TransitStep(mode = TransitMode.WALK), ride("2"))).size)
    }
}
