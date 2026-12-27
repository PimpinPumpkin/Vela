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
        assertNull(routeKey("NE 2nd Avenue"))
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

    @Test fun `a fork toward a business route of the road being driven is not staying on it`() {
        val out = RouteGeometry.stayOnForks(steps("I 80 Business, Sacramento", "I 80"))
        assertEquals("Keep left toward I 80 Business, Sacramento", out[2].instruction)
        // On the business route, a fork toward it is.
        assertEquals("Keep left to stay on I 80 Business", RouteGeometry.stayOnForks(steps("I 80 Business", "I 80 Business"))[2].instruction)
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
        // A sign toward places only is an exit's, whatever road the step carries.
        val places = rampSteps(ManeuverType.RAMP_RIGHT, ref = "I 80", sign = "Mace Boulevard")
        assertEquals("Take the ramp on the right toward Mace Boulevard", places[2].instruction)
        assertEquals(places, RouteGeometry.stayOnForks(places))
        // An exit with no road of its own, though the step carries the highway's ref, as the tile
        // namer's do: whether its line names the ref or nothing.
        val bare = rampSteps(ManeuverType.RAMP_RIGHT, ref = "I 80", road = null)
        assertEquals("Take the ramp on the right", bare[2].instruction)
        assertEquals(bare, RouteGeometry.stayOnForks(bare))
        val refOnly = bare.toMutableList().also {
            it[2] = it[2].copy(instruction = RouteGeometry.osrmPhrase("off ramp", "right", "I 80", null, null, null))
        }
        assertEquals("Take the exit onto I 80", refOnly[2].instruction)
        assertEquals(refOnly, RouteGeometry.stayOnForks(refOnly))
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

    @Test fun `a nameless ramp enters the road of the merge folded into it`() {
        // consolidateExits gives a nameless ramp the merge's road and ref, and its line stays bare.
        val folded = rampSteps(ManeuverType.RAMP_LEFT, ref = null, road = null).let { s ->
            s.toMutableList().also { it[2] = it[2].copy(road = "I 80", ref = "I 80") }
        }
        assertEquals("Take the ramp on the left", folded[2].instruction)
        val out = RouteGeometry.stayOnForks(folded)[2]
        assertEquals(ManeuverType.KEEP_LEFT, out.type)
        assertEquals("Keep left to stay on I 80", out.instruction)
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

    /** On [onName] (with [onRef]), then a keep or fork with no sign onto [road] ([ref]), phrased
     *  as the routers and the tile namer phrase it. */
    private fun keepSteps(
        type: ManeuverType, road: String?, ref: String? = null, onName: String = "Capital City Freeway", onRef: String? = null, sign: String? = null,
    ): List<Maneuver> {
        val side = if (type == ManeuverType.KEEP_LEFT || type == ManeuverType.FORK_LEFT) "slight left" else "slight right"
        return listOf(
            Maneuver(ManeuverType.DEPART, "Head east", pt(0.0), 500.0, 30.0),
            Maneuver(ManeuverType.MERGE, "Merge onto $onName", pt(500.0), 6000.0, 240.0, road = onName, ref = onRef),
            Maneuver(
                type, RouteGeometry.osrmPhrase("fork", side, app.vela.core.nav.instructionRoad(road, ref), sign, null, null), pt(6500.0), 3000.0, 120.0,
                road = road, ref = ref, instructionNoRoad = RouteGeometry.osrmPhrase("fork", side, null, sign, null, null),
            ),
            Maneuver(ManeuverType.ARRIVE, "Arrive", pt(9500.0), 0.0, 0.0),
        )
    }

    @Test fun `a keep with no sign onto the road the car is on says to stay on it`() {
        val s = keepSteps(ManeuverType.KEEP_RIGHT, "Capital City Freeway")
        assertEquals("Keep right onto Capital City Freeway", s[2].instruction)
        val out = RouteGeometry.stayOnForks(s)[2]
        assertEquals("Keep right to stay on Capital City Freeway", out.instruction)
        assertEquals("the type and the form without the street stay", ManeuverType.KEEP_RIGHT, out.type)
        assertEquals("Keep right", out.instructionNoRoad)
        // By route number however it is written, and the ref is what is said.
        val numbered = RouteGeometry.stayOnForks(keepSteps(ManeuverType.FORK_LEFT, "I-80", ref = "I 80", onName = "Interstate 80"))[2]
        assertEquals("Keep left to stay on I 80", numbered.instruction)
        // One name on both, on a freeway known by its number: the number, as the ramp onto it said.
        val byNumber = RouteGeometry.stayOnForks(keepSteps(ManeuverType.FORK_LEFT, "Westside Freeway", ref = "I 5", onName = "Westside Freeway", onRef = "I 5"))[2]
        assertEquals("Keep left to stay on I 5", byNumber.instruction)
        // The road entered is the one the line names: a ref beside another name is not read, as
        // the tile namer gives a step the ref of the highway it leaves.
        val street = keepSteps(ManeuverType.FORK_LEFT, "Mace Boulevard", ref = "I 80", onName = "Interstate 80")
        assertEquals(street, RouteGeometry.stayOnForks(street))
        val freeway = keepSteps(ManeuverType.FORK_LEFT, "Orchard Valley Freeway", ref = "I 80", onName = "Interstate 80")
        assertEquals(freeway, RouteGeometry.stayOnForks(freeway))
        // Another road, by name or by number, keeps its words.
        val other = keepSteps(ManeuverType.KEEP_RIGHT, "Yolo Causeway")
        assertEquals(other, RouteGeometry.stayOnForks(other))
        val otherNumber = keepSteps(ManeuverType.KEEP_RIGHT, "US 50", ref = "US 50", onRef = "I 80")
        assertEquals(otherNumber, RouteGeometry.stayOnForks(otherNumber))
        // A name with a slash in it is one name, said whole.
        val slash = RouteGeometry.stayOnForks(keepSteps(ManeuverType.KEEP_RIGHT, "US 50 HOV/HOT lane", onName = "US 50 HOV/HOT lane"))[2]
        assertEquals("Keep right to stay on US 50 HOV/HOT lane", slash.instruction)
        // A sign toward places keeps its words: the line says where the fork goes.
        val places = keepSteps(ManeuverType.KEEP_RIGHT, "Capital City Freeway", sign = "Davis")
        assertEquals("Keep right toward Davis", places[2].instruction)
        assertEquals(places, RouteGeometry.stayOnForks(places))
    }

    @Test fun `a ramp onto the named road the car is on is a keep that says so`() {
        val r = rampSteps(ManeuverType.RAMP_LEFT, ref = null, road = "Capital City Freeway", onRef = null).let { s ->
            s.toMutableList().also { it[1] = it[1].copy(road = "Capital City Freeway") }
        }
        val out = RouteGeometry.stayOnForks(r)[2]
        assertEquals("Keep left to stay on Capital City Freeway", out.instruction)
        assertEquals(ManeuverType.KEEP_LEFT, out.type)
    }

    @Test fun `a second run changes nothing`() {
        // A fork whose sign named the road, rewritten with its direction: the fork's own ref must
        // not take the direction away the second time.
        val signed = steps("I 80 West, San Francisco: Vallejo", "I 80").let { s ->
            s.toMutableList().also { it[2] = it[2].copy(road = "I 80", ref = "I 80") }
        }
        val signedSigns = steps("I 80 West: San Francisco", "I 80")
        val lists = listOf(
            signed,
            signedSigns,
            rampSteps(ManeuverType.RAMP_LEFT, ref = "I 80"),
            rampSteps(ManeuverType.RAMP_RIGHT, ref = "I 80", sign = "I 80 West: San Francisco"),
            rampSteps(ManeuverType.RAMP_LEFT, ref = "I 80", sign = "I 80 West: San Francisco", exitNo = "52"),
            keepSteps(ManeuverType.KEEP_RIGHT, "Capital City Freeway"),
            keepSteps(ManeuverType.FORK_LEFT, "I-80", ref = "I 80", onName = "Interstate 80"),
        )
        for (l in lists) {
            val once = RouteGeometry.stayOnForks(l)
            assertTrue("${l[2].instruction} was rewritten", once[2].instruction != l[2].instruction)
            assertEquals(once, RouteGeometry.stayOnForks(once))
        }
        assertEquals("Keep left to stay on I 80 West", RouteGeometry.stayOnForks(RouteGeometry.stayOnForks(signed))[2].instruction)
        assertEquals("Take exit 52 to stay on I 80 West", RouteGeometry.stayOnForks(RouteGeometry.stayOnForks(lists[4]))[2].instruction)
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
        val fork = said.filter { it.contains("Keep right", ignoreCase = true) }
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

    /** An exit off one freeway toward another, then a fork on its ramp [exitLen] on, then the next exit 16 km later. */
    private fun exitThenOnward(exitSign: String, forkSign: String, exitLen: Double = 1530.0, forkType: ManeuverType = ManeuverType.KEEP_LEFT) = listOf(
        Maneuver(ManeuverType.DEPART, "Head east on US 50", pt(0.0), 5000.0, 200.0, road = "US 50"),
        Maneuver(ManeuverType.RAMP_RIGHT, "Take the exit toward $exitSign", pt(5000.0), exitLen, 70.0, instructionNoRoad = "Take the exit toward $exitSign"),
        Maneuver(forkType, "Keep left toward $forkSign", pt(5000.0 + exitLen), 16000.0, 600.0, ref = "I 5", instructionNoRoad = "Keep left"),
        Maneuver(ManeuverType.RAMP_RIGHT, "Take exit 504 toward Elk Grove", pt(21000.0 + exitLen), 900.0, 50.0),
        Maneuver(ManeuverType.ARRIVE, "Arrive", pt(22000.0 + exitLen), 0.0, 0.0),
    )

    @Test fun `a fork that only follows the exit's own sign is part of the exit`() {
        val steps = exitThenOnward("I 5 South: Stockton, Pocket Rd", "I 5 South: Stockton")
        // Where Google's steps have nothing at the fork (HybridRoute.stitch asks).
        val out = RouteGeometry.exitTowardNext(RouteGeometry.foldSignedForks(steps) { true })
        assertEquals(listOf(ManeuverType.DEPART, ManeuverType.RAMP_RIGHT, ManeuverType.RAMP_RIGHT, ManeuverType.ARRIVE), out.map { it.type })
        val exit = out[1]
        assertEquals("Take the exit toward I 5 South: Stockton, Pocket Rd", exit.instruction)
        assertEquals(1530.0 + 16000.0, exit.distanceMeters, 0.01)
        assertEquals(70.0 + 600.0, exit.durationSeconds, 0.01)
        // The steps still tile the line, and the road past the fork is the fork's.
        assertEquals(steps.sumOf { it.distanceMeters }, out.sumOf { it.distanceMeters }, 0.01)
        assertEquals("I 5", exit.roadAt(1600.0).second)
        assertNull(exit.roadAt(1500.0).second)
        // A second run changes nothing.
        assertEquals(out, RouteGeometry.exitTowardNext(RouteGeometry.foldSignedForks(out) { true }))
        // Where Google has a step there, or on its own, the fork stays.
        assertEquals(steps, RouteGeometry.foldSignedForks(steps) { false })
        assertEquals(steps, RouteGeometry.exitTowardNext(steps))
    }

    @Test fun `a fork that is a choice stays after the exit`() {
        fun kept(exitSign: String, forkSign: String, exitLen: Double = 1530.0) =
            RouteGeometry.exitTowardNext(RouteGeometry.foldSignedForks(exitThenOnward(exitSign, forkSign, exitLen)) { true }).any { it.type == ManeuverType.KEEP_LEFT }
        // Places only: one of the exit's places, which Google says too.
        assertTrue(kept("Pocket Rd, Florin Rd", "Florin Rd"))
        // A route the exit did not name, or did not name that way.
        assertTrue(kept("I 5 South: Stockton, Pocket Rd", "US 50 East: Stockton"))
        assertTrue(kept("I 5 South: Stockton, Pocket Rd", "I 5 North: Stockton"))
        assertTrue(kept("I 5: Stockton, Pocket Rd", "I 5 South: Stockton"))
        // One of two routes the exit served: the fork picks between them.
        assertTrue(kept("I 5 South, US 50 East: Stockton, Pocket Rd", "I 5 South: Stockton"))
        // A place the exit's sign did not name.
        assertTrue(kept("I 5 South: Stockton, Pocket Rd", "I 5 South: Lodi"))
        // Under 500 m on: it rides on the exit's line, and its lanes narrow the exit's.
        assertTrue(kept("I 5 South: Stockton, Pocket Rd", "I 5 South: Stockton", exitLen = 400.0))
        // Over 2 km on: not the exit's ramp.
        assertTrue(kept("I 5 South: Stockton, Pocket Rd", "I 5 South: Stockton", exitLen = 2500.0))
        // An exit to both ways of the route: the fork picks one, and the exit takes its sign.
        val both = RouteGeometry.exitTowardNext(RouteGeometry.foldSignedForks(exitThenOnward("I 5 North, I 5 South: Woodland, Stockton", "I 5 South: Stockton")) { true })
        assertEquals("Take the exit toward I 5 South: Stockton", both[1].instruction)
        assertEquals(ManeuverType.KEEP_LEFT, both[2].type)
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
