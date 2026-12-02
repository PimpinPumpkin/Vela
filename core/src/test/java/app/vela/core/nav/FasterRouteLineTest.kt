package app.vela.core.nav

import app.vela.core.i18n.NavStringsRegistry
import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.Route
import app.vela.core.model.RouteLeg
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

/** The line said on taking a faster route mid-drive. Davis fixture. */
class FasterRouteLineTest {
    private val a = LatLng(38.5449, -121.7405)
    private val b = LatLng(38.5449, -121.7300)

    private fun route(vararg ms: Maneuver) = Route(listOf(a, b), listOf(RouteLeg(900.0, 60.0, 60.0, ms.toList())), 900.0, 60.0, 60.0)

    @Test fun `a departure is not said, the car is already on the road`() {
        NavStringsRegistry.setLocale(Locale.ENGLISH)
        val r = route(
            Maneuver(ManeuverType.DEPART, "Start your route", a, 900.0, 60.0),
            Maneuver(ManeuverType.ARRIVE, "Arrive", b, 0.0, 0.0),
        )
        assertEquals("Taking the faster route.", fasterRouteLine(r, "Start your route"))
        assertEquals("Taking the faster route.", fasterRouteLine(r, "Head out on I-80 East"))
    }

    @Test fun `a first step that is a turn is still said`() {
        NavStringsRegistry.setLocale(Locale.ENGLISH)
        val r = route(
            Maneuver(ManeuverType.TURN_RIGHT, "Turn right onto Mace Boulevard", a, 900.0, 60.0),
            Maneuver(ManeuverType.ARRIVE, "Arrive", b, 0.0, 0.0),
        )
        assertEquals("Taking the faster route. Turn right onto Mace Boulevard", fasterRouteLine(r, "Turn right onto Mace Boulevard"))
    }

    @Test fun `other languages drop the departure the same way`() {
        NavStringsRegistry.setLocale(Locale.FRENCH)
        val r = route(Maneuver(ManeuverType.DEPART, "Commencez", a, 900.0, 60.0), Maneuver(ManeuverType.ARRIVE, "Arrivée", b, 0.0, 0.0))
        assertEquals("Itinéraire plus rapide.", fasterRouteLine(r, "Commencez"))
        NavStringsRegistry.setLocale(Locale.ENGLISH)
    }
}
