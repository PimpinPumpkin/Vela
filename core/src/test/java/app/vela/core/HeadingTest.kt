package app.vela.core

import app.vela.core.i18n.NavStringsRegistry
import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.Route
import app.vela.core.model.RouteLeg
import app.vela.core.nav.Heading
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import java.util.Locale

class HeadingTest {
    private fun east() = listOf(LatLng(38.5, -121.7), LatLng(38.5, -121.69), LatLng(38.5, -121.68))
    private fun north() = listOf(LatLng(38.5, -121.7), LatLng(38.51, -121.7), LatLng(38.52, -121.7))

    @Test fun cardinalEast() = assertEquals("east", Heading.initialCardinal(east()))
    @Test fun cardinalNorth() = assertEquals("north", Heading.initialCardinal(north()))

    @Test fun injectsCardinalIntoHeadToward() {
        assertEquals("Head east on F St", Heading.withCardinal("Head toward F St", east()))
    }

    @Test fun injectsCardinalIntoBareHead() {
        assertEquals("Head north on F St", Heading.withCardinal("Head F St", north()))
    }

    @Test fun leavesTurnsAlone() {
        assertEquals("Turn left onto Main St", Heading.withCardinal("Turn left onto Main St", east()))
    }

    @Test fun leavesExistingCardinalAlone() {
        assertEquals("Head south on F St", Heading.withCardinal("Head south on F St", east()))
    }

    /** OSRM-primary DEPART phrasing is "Head out on <road>" (osrmPhrase) — the whole "out on" must be
     *  swapped for the cardinal. The old bare-"Head" rewrite doubled it into "Head east on OUT ON F St"
     *  (the reported "it says head out on out on twice when starting navigation"). */
    @Test fun swapsOutOnForTheCardinal() {
        assertEquals("Head east on Elm St", Heading.withCardinal("Head out on Elm St", east()))
        assertEquals("Head north on Elm St", Heading.withCardinal("Head out on Elm St", north()))
        assertEquals("Head east", Heading.withCardinal("Head out", east())) // roadless depart, no dangling "on"
    }

    @After fun english() = NavStringsRegistry.setLocale(Locale.ENGLISH)

    /** A route on [line] whose departure names [road], or no road: the open foot router's step on a
     *  sidewalk, which has no name. Davis fixture. */
    private fun walk(line: List<LatLng>, road: String? = null): Route {
        val words = NavStringsRegistry.current()
        val ms = listOf(
            Maneuver(ManeuverType.DEPART, words.phrase("depart", null, road, null, null, null), line.first(), 1700.0, 1200.0, road = road),
            Maneuver(ManeuverType.ARRIVE, words.phrase("arrive", null, null, null, null, null), line.last(), 0.0, 0.0),
        )
        return Route(line, listOf(RouteLeg(1700.0, 1200.0, null, ms)), 1700.0, 1200.0, null)
    }

    /** "Start your route" said nothing of which way to go: on foot, where the walker can face any
     *  way, a walker set off against the route. A bare departure says its compass direction. */
    @Test fun aBareDepartureSaysWhichWayToSetOff() {
        NavStringsRegistry.setLocale(Locale.ENGLISH)
        val r = walk(east())
        assertEquals("Start your route", r.maneuvers.first().instruction)
        val d = Heading.bareDeparture(r).maneuvers.first()
        assertEquals("Head east", d.instruction)
        assertEquals("Head east", d.spokenInstruction())
        assertEquals("Head north", Heading.bareDeparture(walk(north())).maneuvers.first().instruction)
        // The opener and the start banner, and a named departure spoken with street names off.
        assertEquals("Head east", Heading.withCardinal("Start your route", east()))
    }

    @Test fun aNamedDepartureAndALanguageWithoutTheFormAreLeftAlone() {
        NavStringsRegistry.setLocale(Locale.ENGLISH)
        val named = walk(east(), road = "Russell Boulevard")
        assertSame(named, Heading.bareDeparture(named))
        NavStringsRegistry.setLocale(Locale.FRENCH)
        val fr = walk(east())
        assertSame(fr, Heading.bareDeparture(fr))
        assertEquals("Démarrez votre itinéraire", Heading.withCardinal("Démarrez votre itinéraire", east()))
    }
}
