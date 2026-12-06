package app.vela.core.nav

import app.vela.core.data.RouteGeometry
import app.vela.core.i18n.NavStringsRegistry
import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.Route
import app.vela.core.model.RouteLeg
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/** Forks and ramps name the road they head for, and a fork that keeps the car on its road says so. */
class ForkRouteNamesTest {
    private val lat = 38.5449
    private val lng0 = -121.7405
    private val mPerDegLng = 111_320.0 * Math.cos(Math.toRadians(lat))
    private fun pt(e: Double) = LatLng(lat, lng0 + e / mPerDegLng)
    private val en get() = NavStringsRegistry.current()

    @After fun reset() = NavStringsRegistry.setLocale(Locale.US)

    @Test fun `a route on a sign is read whatever way it is written`() {
        assertEquals("I" to "80", routeKey("I 80 West"))
        assertEquals("I" to "80", routeKey("I-80"))
        assertEquals("I" to "80", routeKey("Interstate 80"))
        assertEquals("US" to "50", routeKey("US 50 East"))
        assertEquals("S" to "113", routeKey("CA 113 North"))
        assertEquals("S" to "99", routeKey("SR 99"))
        assertEquals("S" to "1", routeKey("Highway 1"))
        assertNull(routeKey("Sacramento"))
        assertNull(routeKey("NE 8th Street"))
        assertNull(routeKey("Richards Boulevard"))
    }

    @Test fun `the short repeat of a fork or ramp keeps its first route`() {
        assertEquals("Keep slight right toward I 80 West", en.repeatWithRoute("Keep slight right toward Davis, I 80 West: San Francisco"))
        assertEquals("Take exit 72B toward CA 113 North", en.repeatWithRoute("Take exit 72B toward CA 113 North: Woodland"))
        // A sign with places only says no more than before.
        assertEquals("Take the ramp", en.repeatWithRoute("Take the ramp toward Richards Boulevard"))
        assertEquals("Keep left", en.repeatWithRoute("Keep left"))
    }

    private fun steps(forkSign: String, onRef: String?) = listOf(
        Maneuver(ManeuverType.DEPART, "Head west", pt(0.0), 500.0, 30.0),
        Maneuver(ManeuverType.MERGE, "Merge onto I 80 West", pt(500.0), 2000.0, 80.0, road = "I 80", ref = onRef),
        Maneuver(ManeuverType.FORK_LEFT, "Keep left toward $forkSign", pt(2500.0), 1000.0, 40.0, instructionNoRoad = "Keep left"),
        Maneuver(ManeuverType.ARRIVE, "Arrive", pt(3500.0), 0.0, 0.0),
    )

    @Test fun `a fork toward the road the car is on says to stay on it`() {
        val out = RouteGeometry.stayOnForks(steps("I 80 West, San Francisco: Vallejo", "I 80"))
        assertEquals("Keep left to stay on I 80 West", out[2].instruction)
        assertEquals("the no-street form is untouched", "Keep left", out[2].instructionNoRoad)
    }

    @Test fun `a fork toward another route keeps its sign`() {
        val out = RouteGeometry.stayOnForks(steps("US 50 East, Sacramento", "I 80"))
        assertEquals("Keep left toward US 50 East, Sacramento", out[2].instruction)
        // A route named only by the road name counts as well.
        val byName = RouteGeometry.stayOnForks(steps("I 80 West", null).let { s ->
            s.toMutableList().also { it[1] = it[1].copy(road = "Interstate 80") }
        })
        assertEquals("Keep left to stay on I 80 West", byName[2].instruction)
    }

    @Test fun `a language with no stay-on line keeps its text`() {
        NavStringsRegistry.setLocale(Locale.forLanguageTag("sv"))
        val s = steps("I 80 West", "I 80")
        assertEquals(s[2].instruction, RouteGeometry.stayOnForks(s)[2].instruction)
        // A ramp onto the road too: its text and its type.
        val r = rampSteps(ManeuverType.RAMP_LEFT, ref = "I 80")
        assertEquals(r[2], RouteGeometry.stayOnForks(r)[2])
    }

    /** On I 80, then a ramp phrased as the router phrases it: [sign] after "toward", else "onto"
     *  the ramp's road ([road], or [ref] when it has no name). */
    private fun rampSteps(
        type: ManeuverType, ref: String?, road: String? = ref, sign: String? = null, exitNo: String? = null,
        onRef: String? = "I 80",
    ): List<Maneuver> {
        val side = if (type == ManeuverType.RAMP_LEFT) "left" else "right"
        val kind = if (exitNo != null) "off ramp" else "on ramp"
        return listOf(
            Maneuver(ManeuverType.DEPART, "Head west", pt(0.0), 500.0, 30.0),
            Maneuver(ManeuverType.MERGE, "Merge onto I 80 West", pt(500.0), 19000.0, 700.0, road = "I 80", ref = onRef),
            Maneuver(
                type, RouteGeometry.osrmPhrase(kind, side, road, sign, exitNo, null), pt(19500.0), 3000.0, 120.0, road = road, ref = ref,
                instructionNoRoad = RouteGeometry.osrmPhrase(kind, side, null, sign, exitNo, null),
            ),
            Maneuver(ManeuverType.ARRIVE, "Arrive", pt(22500.0), 0.0, 0.0),
        )
    }

    @Test fun `a ramp onto the road the car is on is a keep that says so`() {
        val r = rampSteps(ManeuverType.RAMP_LEFT, ref = "I 80")
        assertEquals("Take the ramp on the left onto I 80", r[2].instruction)
        val out = RouteGeometry.stayOnForks(r)[2]
        assertEquals("Keep left to stay on I 80", out.instruction)
        assertEquals(ManeuverType.KEEP_LEFT, out.type)
        assertEquals("Keep left", out.instructionNoRoad)
        assertEquals("the road it enters is kept", "I 80", out.ref)
        // The right-hand one.
        val right = RouteGeometry.stayOnForks(rampSteps(ManeuverType.RAMP_RIGHT, ref = "I 80"))[2]
        assertEquals("Keep right to stay on I 80", right.instruction)
        assertEquals(ManeuverType.KEEP_RIGHT, right.type)
        assertEquals("Keep right", right.instructionNoRoad)
    }

    @Test fun `a ramp onto another road keeps its words`() {
        val other = rampSteps(ManeuverType.RAMP_LEFT, ref = "US 50")
        assertEquals(other, RouteGeometry.stayOnForks(other))
        // Another road of the same number.
        val business = rampSteps(ManeuverType.RAMP_RIGHT, ref = "I 80 Business")
        assertEquals(business, RouteGeometry.stayOnForks(business))
        // A sign whose first route is another road says where the ramp goes, whatever its ref.
        val signed = rampSteps(ManeuverType.RAMP_RIGHT, ref = "I 80", road = null, sign = "US 50 East, I 80 West")
        assertEquals(signed, RouteGeometry.stayOnForks(signed))
        // Not on a numbered road.
        val street = rampSteps(ManeuverType.RAMP_LEFT, ref = "I 80", onRef = null).let { s ->
            s.toMutableList().also { it[1] = it[1].copy(road = "Covell Boulevard") }
        }
        assertEquals(street, RouteGeometry.stayOnForks(street))
    }

    @Test fun `a ramp with no ref is read by its name only when the name is a route number`() {
        val none = rampSteps(ManeuverType.RAMP_LEFT, ref = null)
        assertEquals("Take the ramp on the left", none[2].instruction)
        assertEquals(none, RouteGeometry.stayOnForks(none))
        val street = rampSteps(ManeuverType.RAMP_LEFT, ref = null, road = "Mace Boulevard")
        assertEquals(street, RouteGeometry.stayOnForks(street))
        val frontage = rampSteps(ManeuverType.RAMP_LEFT, ref = null, road = "I 80 Frontage Road")
        assertEquals(frontage, RouteGeometry.stayOnForks(frontage))
        val named = RouteGeometry.stayOnForks(rampSteps(ManeuverType.RAMP_LEFT, ref = null, road = "Interstate 80"))[2]
        assertEquals("Keep left to stay on Interstate 80", named.instruction)
        assertEquals(ManeuverType.KEEP_LEFT, named.type)
    }

    @Test fun `a ramp says the direction its ref or its sign gives`() {
        val withRef = RouteGeometry.stayOnForks(rampSteps(ManeuverType.RAMP_LEFT, ref = "I 80 W"))[2]
        assertEquals("Keep left to stay on I 80 W", withRef.instruction)
        val withSign = RouteGeometry.stayOnForks(rampSteps(ManeuverType.RAMP_LEFT, ref = "I 80", sign = "I 80 West: San Francisco"))[2]
        assertEquals("Keep left to stay on I 80 West", withSign.instruction)
        assertEquals(ManeuverType.KEEP_LEFT, withSign.type)
    }

    @Test fun `a numbered exit onto the road keeps its number`() {
        val out = RouteGeometry.stayOnForks(rampSteps(ManeuverType.RAMP_LEFT, ref = "I 80", exitNo = "52"))[2]
        assertEquals("Take exit 52 to stay on I 80", out.instruction)
        assertEquals(ManeuverType.RAMP_LEFT, out.type)
        assertEquals("Take exit 52", out.instructionNoRoad)
    }

    @Test fun `an exit off the road that comes back to it later is still an exit`() {
        val ms = listOf(
            Maneuver(ManeuverType.DEPART, "Head west", pt(0.0), 500.0, 30.0, road = "I 80", ref = "I 80"),
            Maneuver(ManeuverType.RAMP_RIGHT, "Take exit 5 toward Mace Boulevard", pt(500.0), 600.0, 40.0, instructionNoRoad = "Take exit 5 toward Mace Boulevard"),
            Maneuver(ManeuverType.TURN_LEFT, "Turn left onto Mace Boulevard", pt(1100.0), 400.0, 40.0, road = "Mace Boulevard"),
            Maneuver(ManeuverType.RAMP_RIGHT, "Take the ramp on the right onto I 80", pt(1500.0), 2000.0, 90.0, road = "I 80", ref = "I 80"),
            Maneuver(ManeuverType.ARRIVE, "Arrive", pt(3500.0), 0.0, 0.0),
        )
        assertEquals(ms, RouteGeometry.stayOnForks(ms))
    }

    @Test fun `the open router's ramp onto its own road comes out as a keep`() {
        fun step(type: String, mod: String, at: Double, dist: Double, ref: String?) =
            """{"maneuver":{"type":"$type","modifier":"$mod","location":[${pt(at).lng},${pt(at).lat}]},"name":"",""" +
                (ref?.let { """"ref":"$it",""" } ?: "") + """"mode":"driving","distance":$dist,"duration":${dist / 25.0},"intersections":[{}]}"""
        val poly = (0..3).map { pt(it * 1000.0) }
        val json = """{"distance":3000.0,"duration":120.0,"geometry":"${app.vela.core.data.google.PolylineCodec.encode(poly, 6)}","legs":[{"steps":[
            ${step("depart", "right", 0.0, 1000.0, "I 80")},
            ${step("on ramp", "slight left", 1000.0, 2000.0, "I 80")},
            ${step("arrive", "right", 3000.0, 0.0, null)}]}]}"""
        val ms = RouteGeometry.parseOsrmRoute(kotlinx.serialization.json.Json.parseToJsonElement(json) as kotlinx.serialization.json.JsonObject)!!.maneuvers
        assertEquals(ManeuverType.KEEP_LEFT, ms[1].type)
        assertEquals("Keep left to stay on I 80", ms[1].instruction)
    }

    @Test fun `the line at a fork names the route the banner shows`() {
        val poly = (0..300).map { pt(it * 10.0) }
        val ms = listOf(
            Maneuver(ManeuverType.DEPART, "Head east", pt(0.0), 2000.0, 80.0),
            Maneuver(ManeuverType.FORK_RIGHT, "Keep right toward US 50 East, Sacramento: Placerville", pt(2000.0), 1000.0, 40.0, instructionNoRoad = "Keep right"),
            Maneuver(ManeuverType.ARRIVE, "Arrive", pt(3000.0), 0.0, 0.0),
        )
        val r = Route(poly, listOf(RouteLeg(3000.0, 120.0, null, ms)), 3000.0, 120.0, null)
        var st = NavState()
        val said = ArrayList<String>()
        var m = 0.0
        while (m <= 2900.0) {
            val (s, ev) = NavEngine.update(r, st, pt(m), speedMps = 25.0, bearingDeg = 90.0)
            ev.filterIsInstance<NavEvent.Speak>().forEach { said += it.text }
            st = s
            m += 25.0
        }
        val fork = said.filter { "Keep right" in it }
        assertTrue("$said", fork.size >= 2)
        // The first line says the whole sign, the approach repeat says none of it, and the line at
        // the fork names the route.
        assertTrue("$said", "US 50 East" in fork.first() && "Sacramento" in fork.first())
        assertEquals("$said", "Keep right toward US 50 East", fork.last())
        assertTrue("$said", fork.drop(1).dropLast(1).all { "US 50" !in it })
    }

    @Test fun `two forks toward the same route name it once`() {
        val poly = (0..300).map { pt(it * 10.0) }
        val ms = listOf(
            Maneuver(ManeuverType.DEPART, "Head east", pt(0.0), 2000.0, 80.0),
            Maneuver(ManeuverType.FORK_LEFT, "Keep slight left toward I 80 West", pt(2000.0), 100.0, 5.0, instructionNoRoad = "Keep slight left"),
            Maneuver(ManeuverType.FORK_LEFT, "Keep slight left toward I 80 West: Vallejo", pt(2100.0), 900.0, 40.0, instructionNoRoad = "Keep slight left"),
            Maneuver(ManeuverType.ARRIVE, "Arrive", pt(3000.0), 0.0, 0.0),
        )
        val r = Route(poly, listOf(RouteLeg(3000.0, 130.0, null, ms)), 3000.0, 130.0, null)
        var st = NavState()
        val said = ArrayList<String>()
        var m = 0.0
        while (m <= 2900.0) {
            val (s, ev) = NavEngine.update(r, st, pt(m), speedMps = 15.0, bearingDeg = 90.0)
            ev.filterIsInstance<NavEvent.Speak>().forEach { said += it.text }
            st = s
            m += 15.0
        }
        assertTrue("$said", said.none { it.split("I 80 West").size > 2 })
        assertTrue("$said", said.any { it == "Keep slight left toward I 80 West, then keep slight left" })
    }
    private fun exitThenFork(exitSign: String, forkSign: String, exitLen: Double = 322.0) = listOf(
        Maneuver(ManeuverType.FORK_LEFT, "Keep slight left toward Sacramento, South Lake Tahoe", pt(0.0), 5000.0, 200.0),
        Maneuver(ManeuverType.RAMP_RIGHT, "Take exit 4A toward $exitSign", pt(5000.0), exitLen, 20.0, instructionNoRoad = "Take exit 4A toward $exitSign"),
        Maneuver(ManeuverType.FORK_LEFT, "Keep slight left toward $forkSign", pt(5000.0 + exitLen), 1300.0, 60.0),
        Maneuver(ManeuverType.ARRIVE, "Arrive", pt(6700.0), 0.0, 0.0),
    )

    @Test fun `an exit to both directions of a route names the one the fork after it takes`() {
        val out = RouteGeometry.exitTowardNext(exitThenFork("I 5 North, I 5 South: Redding, Los Angeles", "I 5 North: Redding"))
        assertEquals("Take exit 4A toward I 5 North: Redding", out[1].instruction)
        assertEquals("Take exit 4A toward I 5 North: Redding", out[1].instructionNoRoad)
        assertEquals("Take exit 4A toward I 5 North", en.spokenSign(out[1].instruction))
        assertEquals("the fork itself is untouched", "Keep slight left toward I 5 North: Redding", out[2].instruction)
    }

    @Test fun `an exit keeps its sign when it names one direction, the fork names no route, or the fork is far`() {
        val oneWay = exitThenFork("I 5 North: Redding", "I 5 North: Redding")
        assertEquals(oneWay, RouteGeometry.exitTowardNext(oneWay))
        val townsOnly = exitThenFork("I 5 North, I 5 South: Redding, Los Angeles", "Redding")
        assertEquals(townsOnly, RouteGeometry.exitTowardNext(townsOnly))
        val far = exitThenFork("I 5 North, I 5 South: Redding, Los Angeles", "I 5 North: Redding", exitLen = 3000.0)
        assertEquals(far, RouteGeometry.exitTowardNext(far))
        val otherRoute = exitThenFork("I 5 North, I 5 South: Redding, Los Angeles", "US 50 East: Sacramento")
        assertEquals(otherRoute, RouteGeometry.exitTowardNext(otherRoute))
    }
}
