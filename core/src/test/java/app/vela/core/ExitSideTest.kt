package app.vela.core

import app.vela.core.config.TuneOverride
import app.vela.core.data.RouteGeometry
import app.vela.core.i18n.EnNavStrings
import app.vela.core.i18n.NavStrings
import app.vela.core.i18n.NavStringsRegistry
import app.vela.core.model.ExitSign
import app.vela.core.model.LaneSide
import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.Route
import app.vela.core.model.RouteLeg
import app.vela.core.nav.DrivingSide
import app.vela.core.nav.ExitLabel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** An exit that leaves on the other side than exits do there says its side ([RouteGeometry.farSideExits]). */
class ExitSideTest {
    private val at = LatLng(39.70696, -75.59633)

    @Before fun set() { DrivingSide.leftAt = { false } }
    @After fun reset() { DrivingSide.leftAt = null; TuneOverride.reader = null }

    private fun route(type: ManeuverType, text: String, signs: List<ExitSign> = emptyList()): Route {
        val m = Maneuver(type, text, at, 500.0, 20.0, instructionNoRoad = text)
        return Route(listOf(at, LatLng(39.71, -75.60)), listOf(RouteLeg(500.0, 20.0, null, listOf(m))), 500.0, 20.0, null, exitSigns = signs)
    }
    private fun said(r: Route) = RouteGeometry.farSideExits(r).maneuvers.single().instruction

    @Test fun `a left exit says so where traffic keeps right`() {
        assertEquals("Take exit 5 on the left toward DE 141 North: Newport", said(route(ManeuverType.RAMP_LEFT, "Take exit 5 toward DE 141 North: Newport")))
        assertEquals("Take the exit on the left toward Express Lanes", said(route(ManeuverType.RAMP_LEFT, "Take the exit toward Express Lanes")))
        assertEquals("Take the exit on the left", said(route(ManeuverType.RAMP_LEFT, "Take the exit")))
        val twice = RouteGeometry.farSideExits(route(ManeuverType.RAMP_LEFT, "Take the exit toward Express Lanes"))
        assertSame(twice, RouteGeometry.farSideExits(twice))
    }

    @Test fun `an exit on the usual side does not`() {
        assertEquals("Take exit 5 toward Newport", said(route(ManeuverType.RAMP_RIGHT, "Take exit 5 toward Newport")))
        DrivingSide.leftAt = { true }
        assertEquals("Take exit 5 toward Newport", said(route(ManeuverType.RAMP_LEFT, "Take exit 5 toward Newport")))
        assertEquals("Take exit 5 on the right toward Newport", said(route(ManeuverType.RAMP_RIGHT, "Take exit 5 toward Newport")))
    }

    @Test fun `nothing is said where the country is not known, Google has it on the usual side, or the dial is 0`() {
        val left = route(ManeuverType.RAMP_LEFT, "Take the exit toward Newport", listOf(ExitSign(at, null, "Newport", left = false)))
        assertEquals("Take the exit toward Newport", said(left))
        DrivingSide.leftAt = { null }
        assertEquals("Take the exit toward Newport", said(route(ManeuverType.RAMP_LEFT, "Take the exit toward Newport")))
        DrivingSide.leftAt = { false }
        TuneOverride.reader = { if (it == "exitSide") 0.0 else null }
        assertEquals("Take the exit toward Newport", said(route(ManeuverType.RAMP_LEFT, "Take the exit toward Newport")))
    }

    @Test fun `a ramp and a turn keep their words`() {
        for (t in listOf("Take the ramp on the left toward I 80 West", "Turn left onto Elm Street", "Merge onto I 80")) assertEquals(t, EnNavStrings.exitSide(t, true))
    }

    @Test fun `lanes on that side stand in for it`() {
        val exit = "Take exit 5 on the left toward Newport"
        assertEquals("Use the left 2 lanes to take exit 5 toward Newport", EnNavStrings.useLanesToDo(LaneSide.LEFT, 2, exit))
        assertEquals("Use the center lane to take exit 5 on the left toward Newport", EnNavStrings.useLanesToDo(LaneSide.CENTER, 1, exit))
    }

    @Test fun `the turn card's short form and the repeat keep the exit`() {
        assertEquals("Exit 5 toward Newport", EnNavStrings.cue("Take exit 5 on the left toward Newport"))
        assertEquals("Exit toward Newport", EnNavStrings.cue("Take the exit on the left toward Newport"))
        assertEquals("Take the exit on the left", EnNavStrings.repeatShort("Take the exit on the left toward Newport"))
        assertEquals("take the 5 exit on the left, toward Newport", EnNavStrings.expandForSpeech("Take exit 5 on the left toward Newport"))
    }

    @Test fun `every language says each side once, with and without a number`() {
        val all: List<NavStrings> = listOf(
            "en", "fr", "de", "es", "it", "pt", "pt-br", "nl", "ru", "pl", "sv", "uk", "hu", "ro", "zh", "zh-tw", "ja", "th", "he", "fa",
        ).map { NavStringsRegistry.forLanguage(it) }
        assertEquals(20, all.toSet().size)
        for (n in all) for (no in listOf(null, "5", "19A")) for (dest in listOf(null, "Newport")) {
            val plain = n.phrase("off ramp", "slight left", null, dest, no, null)
            val left = n.exitSide(plain, true); val right = n.exitSide(plain, false)
            val name = n.javaClass.simpleName
            println("EXITSIDE $name | $left | $right")
            assertNotEquals("$name: $plain", plain, left)
            assertNotEquals("$name: $plain", left, right)
            assertEquals(name, left, n.exitSide(left, true))
            if (dest != null) assertTrue("$name: $left", left.contains(dest))
            // The map's exit tag reads the number out of the line, side or no side. Persian words a
            // numbered exit and a roundabout's fourth exit alike, so it has no tag.
            if (n !== NavStringsRegistry.forLanguage("fa")) for (t in listOf(plain, left, right)) assertEquals("$name: $t", no, ExitLabel.of(t))
        }
        for (n in all) for (k in 1..6) for (mod in listOf("right", "straight")) {
            val t = n.phrase("roundabout", mod, "Elm Street", null, null, k)
            if (n !== NavStringsRegistry.forLanguage("fa")) assertEquals(t, null, ExitLabel.of(t))
        }
    }
}
