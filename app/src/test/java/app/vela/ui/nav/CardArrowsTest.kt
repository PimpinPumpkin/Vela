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
    fun `ramps forks and keeps wear the slight arrow`() {
        for (t in listOf(ManeuverType.RAMP_LEFT, ManeuverType.FORK_LEFT, ManeuverType.KEEP_LEFT)) {
            assertSame(t.name, cardArrow(ManeuverType.SLIGHT_LEFT), cardArrow(t))
        }
    }

    @Test
    fun `the arrival picture follows the destination's side and is a pin without one`() {
        assertSame(CardArrows.DestinationLeft, cardArrow(ManeuverType.ARRIVE, "left"))
        assertSame(CardArrows.DestinationRight, cardArrow(ManeuverType.ARRIVE, "right"))
        assertSame(CardArrows.Destination, cardArrow(ManeuverType.ARRIVE))
    }
}
