package app.vela.ui.place

import org.junit.Assert.assertEquals
import org.junit.Test

/** The second line of the Safety row on an area sheet whose title already names the area. */
class SafetyAreaUiTest {
    private fun view(area: String, level: ShownLevel, kinds: String?) =
        SafetyView(level, area, emptyList(), "", classified = true, kinds = kinds)

    @Test fun `a city sheet leaves out the city its title already says`() {
        val v = view("Seoul", ShownLevel.LOW, "few reports of any kind")
        assertEquals("few reports of any kind", SafetyUiLogic.secondLine(v, "Seoul"))
        assertEquals("Seoul · few reports of any kind", SafetyUiLogic.secondLine(v))
    }

    @Test fun `a different area name stays, and so does the only text there is`() {
        assertEquals("Jung District · few reports of any kind", SafetyUiLogic.secondLine(view("Jung District", ShownLevel.LOW, "few reports of any kind"), "Seoul"))
        assertEquals("Japan", SafetyUiLogic.secondLine(view("Japan", ShownLevel.MODERATE, null), "Japan"))
        assertEquals("New York City · mostly assaults", SafetyUiLogic.secondLine(view("New York City", ShownLevel.MODERATE, "mostly assaults"), "Brooklyn"))
        assertEquals("mostly assaults", SafetyUiLogic.secondLine(view("New York City", ShownLevel.MODERATE, "mostly assaults"), "New York"))
    }
}
