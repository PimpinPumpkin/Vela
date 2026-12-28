package app.vela.ui.nav

import app.vela.core.model.ManeuverType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class CardArrowsTest {
    @Test
    fun `every maneuver but a roundabout has a card arrow of 72 dp`() {
        for (t in ManeuverType.entries) {
            val g = maneuverGlyph(t)
            if (g == ManeuverGlyph.ROUNDABOUT || g == ManeuverGlyph.UNKNOWN) continue
            assertEquals(t.name, 72f, cardArrow(t).defaultWidth.value, 0f)
        }
    }

    @Test
    fun `a fork is the Y where the road runs on and the bent arrow where it turns off`() {
        for (t in listOf(ManeuverType.FORK_LEFT, ManeuverType.KEEP_LEFT)) {
            assertSame(t.name, CardArrows.ForkLeft, cardArrow(t, ramp = rampShape(t, null, bendDeg = 3.0)))
            assertSame(t.name, CardArrows.ExitLeft, cardArrow(t, ramp = rampShape(t, null, bendDeg = 12.0)))
            assertSame(t.name, CardArrows.ExitLeft, cardArrow(t))
        }
    }

    @Test
    fun `an exit ramp turns off, an entrance ramp is the diagonal, a slight turn has no other road`() {
        val exit = ManeuverType.RAMP_RIGHT
        assertSame(CardArrows.ExitRight, cardArrow(exit, ramp = rampShape(exit, "Take exit 72A toward Richards Blvd")))
        assertSame(CardArrows.ForkRight, cardArrow(exit, ramp = rampShape(exit, "Take the ramp on the right")))
        assertSame(CardArrows.SlightRight, cardArrow(exit, ramp = rampShape(exit, "Turn slightly right to merge onto I 80 E")))
        val slight = ManeuverType.SLIGHT_LEFT
        assertSame(CardArrows.SlightLeft, cardArrow(slight, ramp = rampShape(slight, "Slight left", bendDeg = 3.0)))
    }

    @Test
    fun `the arrival picture follows the destination's side and is a pin without one`() {
        assertSame(CardArrows.DestinationLeft, cardArrow(ManeuverType.ARRIVE, "left"))
        assertSame(CardArrows.DestinationRight, cardArrow(ManeuverType.ARRIVE, "right"))
        assertSame(CardArrows.Destination, cardArrow(ManeuverType.ARRIVE))
    }
}
