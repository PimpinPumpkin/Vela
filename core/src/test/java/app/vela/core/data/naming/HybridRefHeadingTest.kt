package app.vela.core.data.naming

import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.RoadRename
import app.vela.core.model.StepName
import app.vela.core.nav.roadLabelAt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * A step onto a numbered road takes the direction Google's step there signs it with, so the turn
 * card says "NORTH" beside the shield as Google's does. San Francisco fixture: the turn onto
 * 19th Avenue, CA 1, which Google writes "Turn left onto CA-1 N".
 */
class HybridRefHeadingTest {
    private val corner = LatLng(37.7345, -122.4755)
    private fun onto(ref: String?, road: String? = "19th Avenue") =
        Maneuver(ManeuverType.TURN_LEFT, "Turn left onto 19th Avenue", corner, 2000.0, 120.0, road = road, ref = ref)

    private fun run(m: Maneuver, google: String?, at: Double = 1000.0, googleAt: Double = 1000.0) =
        HybridRoute.headRefs(listOf(m), listOf(at), listOf(StepName(corner, google, true))) { googleAt }.single()

    @Test fun `the number takes Google's direction`() {
        val out = run(onto("CA 1"), "CA-1 N")
        assertEquals("N", out.refHeading)
        assertEquals("CA 1 N", out.shieldRef)
        assertEquals("CA 1", out.ref)
    }

    @Test fun `a name and a number in one Google step`() {
        assertEquals("N", run(onto("CA 1"), "19th Ave/CA-1 N").refHeading)
    }

    @Test fun `another number, no direction, too far, or a ref that has one is left alone`() {
        val m = onto("CA 1")
        assertSame(m, run(m, "CA-35 N"))
        assertSame(m, run(m, "CA-1"))
        assertSame(m, run(m, "CA-1 N", googleAt = 1200.0))
        assertSame(m, run(m, "CA-1 N", googleAt = 500.0))
        val signed = onto("CA 1 S")
        assertSame(signed, run(signed, "CA-1 N"))
        val bare = onto(null)
        assertSame(bare, run(bare, "CA-1 N"))
    }

    @Test fun `the direction stays on while the road keeps its number`() {
        val m = onto("CA 1").copy(
            refHeading = "N",
            renames = listOf(RoadRename(500.0, "Crossover Drive", "CA 1"), RoadRename(1500.0, "Geary Boulevard", null)),
        )
        assertEquals("CA 1 N", m.shieldRefAt(600.0))
        assertNull(m.shieldRefAt(1600.0))
    }

    @Test fun `an open route sent as it was takes Google's direction too`() {
        fun north(m: Double) = LatLng(corner.lat + m / 111_320.0, corner.lng)
        val line = (0..15).map { north(it * 100.0) }
        val ms = listOf(
            Maneuver(ManeuverType.DEPART, "Head north", line[0], 500.0, 40.0),
            onto("CA 1").copy(location = line[5], distanceMeters = 1000.0),
            Maneuver(ManeuverType.ARRIVE, "Arrive", line[15], 0.0, 0.0),
        )
        val route = app.vela.core.model.Route(line, listOf(app.vela.core.model.RouteLeg(1500.0, 120.0, 120.0, ms)), 1500.0, 120.0, 120.0)
        val out = HybridRoute.headRoute(route, listOf(StepName(line[5], "CA-1 N", true)))
        assertEquals(listOf(null, "N", null), out.maneuvers.map { it.refHeading })
        assertSame(route, HybridRoute.headRoute(route, listOf(StepName(line[5], "CA-35 N", true))))
    }

    @Test fun `a road that takes the number with no turn takes Google's letter there`() {
        val m = onto(null, road = "Lincoln Way").copy(renames = listOf(RoadRename(500.0, null, "CA 1")))
        val out = HybridRoute.headRefs(listOf(m), listOf(1000.0), listOf(StepName(corner, "CA-1 N", null))) { 1520.0 }.single()
        assertEquals("N", out.renames.single().refHeading)
        assertEquals("CA 1 N", out.shieldRefAt(600.0))
        assertNull(out.shieldRefAt(400.0))
    }

    private fun intoArrival(arriveRef: String, leg: Maneuver? = null): List<Maneuver> {
        val depart = leg ?: Maneuver(ManeuverType.DEPART, "Head north on Lincoln Way", corner, 2000.0, 120.0, road = "Lincoln Way",
            renames = listOf(RoadRename(300.0, "Martin Luther King Jr Drive", null), RoadRename(800.0, null, "CA 1")))
        val arrive = Maneuver(ManeuverType.ARRIVE, "Arrive", corner, 0.0, 0.0, ref = arriveRef)
        return HybridRoute.headRefs(listOf(depart, arrive), listOf(0.0, 2000.0), listOf(StepName(corner, "${arriveRef.replace(' ', '-')} N", null))) { 1960.0 }
    }

    @Test fun `the stretch into an arrival on the number takes the arrival's letter`() {
        val out = intoArrival("CA 1")
        assertEquals("N", out[1].refHeading)
        assertEquals(listOf(null, "N"), out[0].renames.map { it.refHeading })
        assertEquals("CA 1 N", roadLabelAt(out, 1, 500.0))
        assertNull(out[0].shieldRefAt(500.0))
    }

    @Test fun `an arrival on another number, or a stretch with its own letter, is left alone`() {
        assertEquals(listOf(null, null), intoArrival("CA 35")[0].renames.map { it.refHeading })
        val signed = onto("CA 1").copy(type = ManeuverType.DEPART, refHeading = "S")
        assertEquals("S", intoArrival("CA 1", signed)[0].refHeading)
        val whole = onto("CA 1").copy(type = ManeuverType.DEPART)
        assertEquals("N", intoArrival("CA 1", whole)[0].refHeading)
    }

    @Test fun `the pill gives a number-only stretch Google's direction`() {
        val m = onto("CA 1", road = null).copy(refHeading = "N")
        val arrive = Maneuver(ManeuverType.ARRIVE, "Arrive", corner, 0.0, 0.0)
        assertEquals("CA 1 N", roadLabelAt(listOf(m, arrive), 1, 500.0))
        assertNull(onto(null).copy(refHeading = "N").shieldRefAt(10.0))
    }
}
