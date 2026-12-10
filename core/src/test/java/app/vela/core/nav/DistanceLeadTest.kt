package app.vela.core.nav

import app.vela.core.config.TuneOverride
import app.vela.core.i18n.EnNavStrings
import app.vela.core.i18n.NavStringsRegistry
import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.Route
import app.vela.core.model.RouteLeg
import app.vela.core.model.RouteSource
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Locale

/** An English approach line is one sentence: the instruction after "In 500 feet," starts lower case. */
class DistanceLeadTest {
    private val en = EnNavStrings
    private val lat = 38.5449
    private val lng0 = -121.7405
    private val mPerDegLng = 111_320.0 * Math.cos(Math.toRadians(lat))
    private fun pt(e: Double) = LatLng(lat, lng0 + e / mPerDegLng)

    @Before fun english() = NavStringsRegistry.setLocale(Locale.US)
    @After fun reset() { TuneOverride.reader = null }

    @Test fun `a turn after its distance starts lower case`() {
        assertEquals("In half a mile, turn right onto Covell Boulevard", en.inThen("half a mile", "Turn right onto Covell Boulevard"))
        assertEquals("In a quarter mile, turn left onto F Street", en.inThen("a quarter mile", "Turn left onto F Street"))
    }

    @Test fun `a roundabout and the destination after their distance start lower case`() {
        assertEquals(
            "In 500 feet, at the roundabout, take the 2nd exit onto Anderson Road",
            en.inThen("500 feet", "At the roundabout, take the 2nd exit onto Anderson Road"),
        )
        assertEquals("In 500 feet, your destination will be on the left", en.inThen("500 feet", en.destinationWillBe(true)))
        assertEquals("In 500 feet, you will arrive at your destination", en.inThen("500 feet", en.destinationWillBe(null)))
    }

    @Test fun `a lane line, a light and a fork after their distance start lower case`() {
        assertEquals("In 800 feet, use the right lane to take exit 72", en.inThen("800 feet", en.useLanesToDo(app.vela.core.model.LaneSide.RIGHT, 1, "Take exit 72")))
        assertEquals("In 800 feet, go past this light, then turn left", en.inThen("800 feet", "Go past this light, then turn left"))
        assertEquals("In half a mile, keep left toward US 50 East", en.inThen("half a mile", "Keep left toward US 50 East"))
        assertEquals("In 800 feet, merge onto I 80 East", en.inThen("800 feet", "Merge onto I 80 East"))
    }

    @Test fun `a name or a route number at the start keeps its capital`() {
        assertEquals("In 500 feet, I 80 East", en.inThen("500 feet", "I 80 East"))
        assertEquals("In 500 feet, US 50 West", en.inThen("500 feet", "US 50 West"))
        assertEquals("In 500 feet, Davis Food Co-op will be on your right", en.inThen("500 feet", en.stopAhead("Davis Food Co-op", false)))
        // A stop's own line keeps its name whatever its first word is.
        assertEquals("In 500 feet, Keep Fit Davis will be on your right", en.inThenName("500 feet", en.stopAhead("Keep Fit Davis", false)))
        // With no name it is "your stop".
        assertEquals("In 500 feet, your stop will be ahead", en.inThen("500 feet", en.stopAhead("", null)))
    }

    @Test fun `the dial keeps the instruction as written`() {
        TuneOverride.reader = { key -> if (key == "lowerAfterDistance") 0.0 else null }
        assertEquals("In half a mile, Turn right onto Covell Boulevard", en.inThen("half a mile", "Turn right onto Covell Boulevard"))
        // A value that is no number leaves the rule on.
        TuneOverride.reader = { key -> if (key == "lowerAfterDistance") Double.NaN else null }
        assertEquals("In half a mile, turn right onto Covell Boulevard", en.inThen("half a mile", "Turn right onto Covell Boulevard"))
    }

    @Test fun `a transit line's letter after a lowered take stays a letter`() {
        assertEquals("In 500 feet, take N, toward Ocean Beach", en.expandForSpeech(en.inThen("500 feet", "Take N toward Ocean Beach")))
    }

    // A Google line named from the tiles (GOOGLE_HYBRID): a right turn onto a named street, then a
    // roundabout, then the end. Straight east: the voice reads distances along the line only.
    private fun hybrid(): Route {
        val poly = (0..300).map { pt(it * 10.0) }
        val ms = listOf(
            Maneuver(ManeuverType.DEPART, "Head east on Covell Boulevard", pt(0.0), 1200.0, 120.0, road = "Covell Boulevard"),
            Maneuver(ManeuverType.TURN_RIGHT, "Turn right onto F Street", pt(1200.0), 900.0, 90.0, road = "F Street", instructionNoRoad = "Turn right"),
            Maneuver(ManeuverType.ROUNDABOUT, "At the roundabout, take the 2nd exit onto Anderson Road", pt(2100.0), 30.0, 3.0, road = "Anderson Road", roundaboutExit = 2),
            Maneuver(ManeuverType.EXIT_ROUNDABOUT, "At the roundabout, take the 2nd exit onto Anderson Road", pt(2130.0), 870.0, 87.0, road = "Anderson Road", roundaboutExit = 2),
            Maneuver(ManeuverType.ARRIVE, "Your destination is on the left", pt(3000.0), 0.0, 0.0, side = "left"),
        )
        return Route(poly, listOf(RouteLeg(3000.0, 300.0, null, ms)), 3000.0, 300.0, null, source = RouteSource.GOOGLE_HYBRID)
    }

    @Test fun `a drive on a Google line says each distance and its instruction as one sentence`() {
        val r = hybrid()
        var st = NavState()
        val said = ArrayList<String>()
        var m = 0.0
        while (m <= 3000.0 && !st.arrived) {
            val (s, ev) = NavEngine.update(r, st, pt(m), speedMps = 12.0, bearingDeg = 90.0, cornerQuiet = true)
            st = s
            ev.filterIsInstance<NavEvent.Speak>().forEach { said += it.text }
            m += 6.0
        }
        val withDistance = said.filter { it.startsWith("In ") }
        assertTrue("$said", withDistance.size >= 3)
        // Every line with a distance goes on in lower case after its comma.
        assertTrue("$said", withDistance.all { it.substringAfter(", ").first().isLowerCase() })
        assertTrue("$said", said.any { it.endsWith("turn right onto F Street") })
        assertTrue("$said", said.any { it.contains(", at the roundabout, take the 2nd exit onto Anderson Road") })
        assertTrue("$said", said.any { it.endsWith(", your destination will be on the left") })
        // The prepared lines are the same words, so the voice plays them without a new render.
        val prepared = NavEngine.upcomingPrompts(r, 1, emptySet(), 12.0, false, cornerQuiet = true)
        assertTrue("$prepared", prepared.filter { it.startsWith("In ") }.all { it.substringAfter(", ").first().isLowerCase() })
    }
}
