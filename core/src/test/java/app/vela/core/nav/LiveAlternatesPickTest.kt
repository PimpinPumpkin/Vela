package app.vela.core.nav

import app.vela.core.model.LatLng
import app.vela.core.model.Route
import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which of the routes the picker offered stay on the map ([LiveAlternates.pick]), driving and on foot. */
class LiveAlternatesPickTest {
    private val n = 30

    /** A north-going 3 km line; [bowDeg] swings it east and back (0 = the driven line itself). */
    private fun line(bowDeg: Double, steps: Int = n, endShort: Int = 0): List<LatLng> =
        (0..steps - endShort).map { i ->
            LatLng(38.55 + i * 0.0009, -121.75 + bowDeg * sin(PI * i / steps))
        }

    private fun route(poly: List<LatLng>, eta: Double = 600.0) = Route(
        polyline = poly, legs = emptyList(), distanceMeters = 3000.0, durationSeconds = eta, durationInTrafficSeconds = eta,
    )

    private val driven = route(line(0.0))
    private val dest = driven.polyline.last()

    private fun pick(routes: List<Route>, rules: LiveAlternates.Rules = LiveAlternates.Rules.DRIVE, stops: List<LatLng> = emptyList(), apart: Route? = null) =
        LiveAlternates.pick(routes.map { LiveAlternates.Other(it, 0.0) }, driven, apart, stops, dest, rules).map { it.route }

    @Test fun aRouteThatSplitsAndRejoinsIsAnAlternate() {
        val alt = route(line(0.01), 650.0) // 700 m east at its widest, same destination
        assertEquals(listOf(alt), pick(listOf(driven, alt)))
    }

    @Test fun theDrivenRouteAndNearCopiesOfItAreNotAlternates() {
        val copy = route(line(0.0004)) // ~30 m wide: same road
        assertTrue(pick(listOf(driven, copy)).isEmpty())
    }

    @Test fun aRouteThatDoesNotReachTheDestinationIsDropped() {
        val short = route(line(0.01, endShort = 10))
        assertTrue(pick(listOf(short)).isEmpty())
    }

    @Test fun atMostTwoAreKeptInOrder() {
        val a = route(line(0.01), 640.0); val b = route(line(0.02), 700.0); val c = route(line(0.03), 760.0)
        assertEquals(listOf(a, b), pick(listOf(driven, a, b, c)))
    }

    @Test fun onFootTheNextStreetOverIsAnotherWayAndForACarItIsNot() {
        val blockOver = route(line(0.0016), 660.0) // about 110 m east at its widest
        assertTrue(pick(listOf(blockOver)).isEmpty())
        assertEquals(listOf(blockOver), pick(listOf(blockOver), LiveAlternates.Rules.WALK))
        assertTrue(pick(listOf(route(line(0.0002))), LiveAlternates.Rules.WALK).isEmpty()) // the walked street itself
        assertEquals(null, LiveAlternates.Rules.of(app.vela.core.model.TravelMode.BICYCLE))
    }

    @Test fun oneOnOfferAsAFasterRouteIsLeftOut() {
        val alt = route(line(0.01), 650.0)
        assertTrue(pick(listOf(alt), apart = alt).isEmpty())
    }

    @Test fun aShorterReplyKeepsAWayThatIsStillThere() {
        val a = LiveAlternates.Other(route(line(0.01), 640.0), 40.0)
        val b = LiveAlternates.Other(route(line(-0.01), 700.0), 100.0)
        val rules = LiveAlternates.Rules.DRIVE
        assertEquals(listOf(a), LiveAlternates.merge(emptyList(), listOf(a), driven, null, emptyList(), dest, rules))
        val fresh = a.copy(moreS = 20.0)
        assertEquals(listOf(fresh, b), LiveAlternates.merge(listOf(fresh), listOf(a, b), driven, null, emptyList(), dest, rules))
    }

    @Test fun aChangeOfRouteKeepsTheOneLeftAndTellsTheTimesAgainstTheNewOne() {
        val b = route(line(0.01), 660.0)
        val c = route(line(-0.01), 700.0)
        val rules = LiveAlternates.Rules.DRIVE
        val onB = LiveAlternates.afterSwap(listOf(LiveAlternates.Other(b, 60.0), LiveAlternates.Other(c, 100.0)), driven, b, 60.0, rules)
        assertEquals(listOf(LiveAlternates.Other(driven, -60.0), LiveAlternates.Other(c, 40.0)), onB)
        // And straight back.
        val back = LiveAlternates.afterSwap(onB, b, driven, -60.0, rules)
        assertEquals(listOf(LiveAlternates.Other(b, 60.0), LiveAlternates.Other(c, 100.0)), back)
    }

    @Test fun aRouteThatMissesAStopIsDropped() {
        val stop = LatLng(38.55 + 15 * 0.0009, -121.75) // on the driven line, 1.4 km from the alternate
        assertTrue(pick(listOf(route(line(0.02))), stops = listOf(stop)).isEmpty())
    }
}
