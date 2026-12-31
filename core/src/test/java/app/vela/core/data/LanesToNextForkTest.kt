package app.vela.core.data

import app.vela.core.data.google.PolylineCodec
import app.vela.core.i18n.NavStringsRegistry
import app.vela.core.model.Lane
import app.vela.core.model.LaneSide
import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.Route
import app.vela.core.model.laneGuidance
import app.vela.core.nav.NavEngine
import app.vela.core.nav.NavEvent
import app.vela.core.nav.NavState
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * An exit or fork followed closely by a fork to the same side keeps only the lanes that lead to
 * that fork's lanes ([RouteGeometry.lanesToNextFork]). Synthetic steps on a straight line north
 * from a Davis fixture point; the roads and exit numbers are made up.
 */
class LanesToNextForkTest {
    private val o = LatLng(38.40, -121.70)
    private fun at(m: Double) = LatLng(o.lat + m / 111_320.0, o.lng)

    /** Lanes from a short form, left to right: each lane's arrows joined by '/', '*' when usable.
     *  n none, s straight, sl/sr slight left/right. */
    private fun lanes(spec: String): List<Lane> = spec.trim().split(Regex("\\s+")).map { t ->
        val ok = t.endsWith("*")
        Lane(t.removeSuffix("*").split('/').map { a ->
            when (a) { "n" -> "none"; "s" -> "straight"; "sl" -> "slight left"; "sr" -> "slight right"; else -> a }
        }, ok)
    }

    private fun mask(ls: List<Lane>) = ls.joinToString("") { if (it.valid) "X" else "." }

    /** Depart, [first] at 2000 m running [gapM] to [second], then the arrival. */
    private fun steps(first: Maneuver, gapM: Double, second: Maneuver): List<Maneuver> = listOf(
        Maneuver(ManeuverType.DEPART, "Head north on I 80", at(0.0), 2000.0, 70.0),
        first.copy(location = at(2000.0), distanceMeters = gapM),
        second.copy(location = at(2000.0 + gapM), distanceMeters = 2000.0),
        Maneuver(ManeuverType.ARRIVE, "Arrive", at(4000.0 + gapM), 0.0, 0.0),
    )

    private fun exit(spec: String, right: Boolean = true) = Maneuver(
        if (right) ManeuverType.RAMP_RIGHT else ManeuverType.RAMP_LEFT, "Take exit 10 toward Example City", o, 0.0, 20.0, lanes = lanes(spec),
    )
    private fun fork(spec: String, right: Boolean = true) = Maneuver(
        if (right) ManeuverType.FORK_RIGHT else ManeuverType.FORK_LEFT, "Keep ${if (right) "right" else "left"} toward Sample Town", o, 0.0, 80.0, lanes = lanes(spec),
    )

    /** The first step's lanes after the pass, as a mask. */
    private fun firstAfter(first: Maneuver, gapM: Double, second: Maneuver): String =
        mask(RouteGeometry.lanesToNextFork(steps(first, gapM, second))[1].lanes)

    @Test fun `an exit whose ramp forks right keeps the one lane that feeds the ramp's right lane`() {
        val out = RouteGeometry.lanesToNextFork(steps(exit("n n n s/sr* sr*"), 347.0, fork("sl sr*")))
        assertEquals("....X", mask(out[1].lanes))
        assertEquals(LaneSide.RIGHT to 1, laneGuidance(out[1].lanes)!!.let { it.side to it.count })
        // The dropped lane is marked; the fork's own lanes are as the router gave them.
        assertEquals(listOf(false, false, false, true, false), out[1].lanes.map { it.awayFromNext })
        assertEquals(".X", mask(out[2].lanes))
        assertEquals(out[2], steps(exit("n n n s/sr* sr*"), 347.0, fork("sl sr*"))[2])
    }

    @Test fun `the same from the open router's reply, said on a drive and shown on the card`() {
        val r = osrmExitThenFork(347.0)
        val ms = r.maneuvers
        val ramp = ms.first { it.type == ManeuverType.RAMP_RIGHT }
        val split = ms.first { it.type == ManeuverType.FORK_RIGHT }
        assertEquals("....X", mask(ramp.lanes))
        assertEquals(".X", mask(split.lanes))
        val said = drive(r)
        assertTrue(said.joinToString("\n"), said.none { "right 2 lanes" in it })
        assertTrue(said.joinToString("\n"), said.any { it.contains("Use the right lane to take exit 10") })
        assertTrue(said.joinToString("\n"), said.any { it.contains("use the right lane to keep right") })
    }

    @Test fun `a fork far past the exit leaves the exit's lanes alone`() {
        assertEquals("....X", firstAfter(exit("n n n s/sr* sr*"), 480.0, fork("sl sr*")))
        assertEquals("...XX", firstAfter(exit("n n n s/sr* sr*"), 500.0, fork("sl sr*")))
        assertEquals("...XX", firstAfter(exit("n n n s/sr* sr*"), 520.0, fork("sl sr*")))
        assertEquals("...XX", firstAfter(exit("n n n s/sr* sr*"), 800.0, fork("sl sr*")))
        // The voice then gives the fork its own lines, with its lanes, and the exit both lanes.
        val said = drive(osrmExitThenFork(800.0))
        assertTrue(said.joinToString("\n"), said.any { it.contains("Use the right 2 lanes to take exit 10") })
    }

    @Test fun `a fork to the other side leaves the exit's lanes alone`() {
        assertEquals("...XX", firstAfter(exit("n n n s/sr* sr*"), 347.0, fork("sl* sr", right = false)))
        assertEquals("XX...", firstAfter(exit("sl* sl/s* n n n", right = false), 347.0, fork("sl sr*")))
    }

    @Test fun `a left exit and a left fork keep the leftmost lanes`() {
        assertEquals("X....", firstAfter(exit("sl* sl/s* n n n", right = false), 347.0, fork("sl* sr", right = false)))
    }

    @Test fun `a ramp of three lanes and a fork that takes two`() {
        // As many usable lanes at the exit as the ramp has: they map one to one, two are kept.
        assertEquals("..XX", firstAfter(exit("s s/sr* sr* sr*"), 347.0, fork("sl sr* sr*")))
        // Two usable lanes onto a ramp of three: the ramp gained a lane, which may begin on the
        // right and push the exit's second lane onto the left branch. Only the right lane is sure.
        assertEquals("...X", firstAfter(exit("s s s/sr* sr*"), 347.0, fork("sl sr* sr*")))
        // A fork that takes one of the three: still the right lane, the nearest it.
        assertEquals("...X", firstAfter(exit("s s s/sr* sr*"), 347.0, fork("sl sl sr*")))
        // The road gains two lanes and the fork takes three of four: one is sure.
        assertEquals("...X", firstAfter(exit("s s s/sr* sr*"), 347.0, fork("sl sr* sr* sr*")))
        // Three usable lanes onto a ramp of two (a lane ends): the fork's one lane is fed by the
        // exit's right lane whichever lane ends.
        assertEquals("....X", firstAfter(exit("s s sr* sr* sr*"), 347.0, fork("sl sr*")))
    }

    @Test fun `steps with no lanes are not touched`() {
        val none = steps(exit("n n n s/sr* sr*").copy(lanes = emptyList()), 347.0, fork("sl sr*"))
        assertEquals(none, RouteGeometry.lanesToNextFork(none))
        val forkBare = steps(exit("n n n s/sr* sr*"), 347.0, fork("sl sr*").copy(lanes = emptyList()))
        assertEquals(forkBare, RouteGeometry.lanesToNextFork(forkBare))
        val neither = steps(exit("n").copy(lanes = emptyList()), 347.0, fork("n").copy(lanes = emptyList()))
        assertSame(neither, RouteGeometry.lanesToNextFork(neither))
        // A fork every lane takes, or one with a single lane, gives nothing to narrow to.
        assertEquals("...XX", firstAfter(exit("n n n s/sr* sr*"), 347.0, fork("sl/sr* sr*")))
        assertEquals("...XX", firstAfter(exit("n n n s/sr* sr*"), 347.0, fork("sr*")))
    }

    @Test fun `an exit with one usable lane is left as it is`() {
        assertEquals("....X", firstAfter(exit("n n n s sr*"), 347.0, fork("sl sr*")))
        assertEquals("...X.", firstAfter(exit("n n n sr* s"), 347.0, fork("sl sr*")))
    }

    @Test fun `the guards`() {
        // A fork whose usable lanes are not at its own side, and an exit whose are at the far edge.
        assertEquals("...XX", firstAfter(exit("n n n s/sr* sr*"), 347.0, fork("sr* sl")))
        assertEquals("...XX", firstAfter(exit("n n n s/sr* sr*"), 347.0, fork("sl sr*", right = false)))
        assertEquals("XX...", firstAfter(exit("s/sr* sr* n n n"), 347.0, fork("sl sr*")))
        // A next step that is not a fork or keep (a merge, a turn).
        val merge = fork("sl sr*").copy(type = ManeuverType.MERGE)
        assertEquals("...XX", firstAfter(exit("n n n s/sr* sr*"), 347.0, merge))
        val turn = fork("sl sr*").copy(type = ManeuverType.TURN_RIGHT)
        assertEquals("...XX", firstAfter(exit("n n n s/sr* sr*"), 347.0, turn))
        // A plain turn is not narrowed by a fork after it.
        assertEquals("...XX", firstAfter(exit("n n n s/sr* sr*").copy(type = ManeuverType.TURN_RIGHT), 347.0, fork("sl sr*")))
        // A keep counts as a fork, first or second.
        assertEquals("....X", firstAfter(exit("n n n s/sr* sr*"), 347.0, fork("sl sr*").copy(type = ManeuverType.KEEP_RIGHT)))
        assertEquals("....X", firstAfter(exit("n n n s/sr* sr*").copy(type = ManeuverType.KEEP_RIGHT), 347.0, fork("sl sr*")))
    }

    @Test fun `a chain of forks passes its lanes back`() {
        val list = listOf(
            Maneuver(ManeuverType.DEPART, "Head north on I 80", at(0.0), 2000.0, 70.0),
            exit("s s/sr* sr* sr*").copy(location = at(2000.0), distanceMeters = 300.0),
            fork("sl sr* sr*").copy(location = at(2300.0), distanceMeters = 250.0),
            fork("sl sr*").copy(location = at(2550.0), distanceMeters = 2000.0),
            Maneuver(ManeuverType.ARRIVE, "Arrive", at(4550.0), 0.0, 0.0),
        )
        val out = RouteGeometry.lanesToNextFork(list)
        assertEquals(".X", mask(out[3].lanes))
        assertEquals("..X", mask(out[2].lanes))
        assertEquals("...X", mask(out[1].lanes))
    }

    @Test fun `running it again gives the same, and a changed next step gets the router's lanes back`() {
        val once = RouteGeometry.lanesToNextFork(steps(exit("s s/sr* sr* sr*"), 347.0, fork("sl sr* sr*")))
        assertEquals("..XX", mask(once[1].lanes))
        assertEquals(once, RouteGeometry.lanesToNextFork(once))
        // The fork after it replaced by one to the other side: the exit's three lanes again.
        val other = once.toMutableList().apply { this[2] = fork("sl* sr", right = false).copy(location = at(2347.0), distanceMeters = 2000.0) }
        val back = RouteGeometry.lanesToNextFork(other)
        assertEquals(".XXX", mask(back[1].lanes))
        assertTrue(back[1].lanes.none { it.awayFromNext })
        assertEquals(exit("s s/sr* sr* sr*").lanes, back[1].lanes)
    }

    @Test fun `it never widens the advice, never empties it, and keeps the lanes nearest the fork's side`() {
        for (n in 2..6) for (usable in 1 until n) for (ramp in 2..5) for (forkUsable in 1 until ramp) {
            val first = "s ".repeat(n - usable) + "sr* ".repeat(usable)
            val second = "sl ".repeat(ramp - forkUsable) + "sr* ".repeat(forkUsable)
            val before = lanes(first)
            val after = RouteGeometry.lanesToNextFork(steps(exit(first), 347.0, fork(second)))[1].lanes
            val tag = "$first| $second"
            assertTrue(tag, after.indices.all { !after[it].valid || before[it].valid })
            assertTrue(tag, after.any { it.valid })
            assertEquals(tag, n - 1, after.indexOfLast { it.valid })
            val g = laneGuidance(after)
            if (after.count { it.valid } < n) assertEquals(tag, LaneSide.RIGHT, g!!.side)
            assertTrue(tag, after.count { it.valid } <= maxOf(1, forkUsable))
        }
    }

    @Test fun `every language says the narrowed count in its own words`() {
        val g = laneGuidance(RouteGeometry.lanesToNextFork(steps(exit("n n n s/sr* sr*"), 347.0, fork("sl sr*")))[1].lanes)!!
        for (code in listOf("en", "fr", "de", "es", "ca", "ja", "he")) {
            val ns = NavStringsRegistry.forLanguage(code)
            assertEquals(code, ns.useLanes(LaneSide.RIGHT, 1), ns.useLanes(g.side, g.count))
            assertFalse(code, ns.useLanes(LaneSide.RIGHT, 1) == ns.useLanes(LaneSide.RIGHT, 2))
        }
    }

    /** The open router's reply for a freeway north, exit 10 to the right with five lanes at the
     *  gore (the right two usable), and the ramp forking right [gapM] meters on (two lanes, the
     *  right one usable). */
    private fun osrmExitThenFork(gapM: Double): Route {
        val total = 4000.0 + gapM
        val poly = (0..(total / 50.0).toInt()).map { at(it * 50.0) } + at(total)
        fun loc(m: Double) = at(m).let { "[${it.lng},${it.lat}]" }
        fun ln(vararg l: Pair<String, Boolean>) =
            l.joinToString(",", "[", "]") { (ind, ok) -> """{"indications":[${ind.split('/').joinToString(",") { "\"$it\"" }}],"valid":$ok}""" }
        val gore = ln("none" to false, "none" to false, "none" to false, "straight/slight right" to true, "slight right" to true)
        val split = ln("slight left" to false, "slight right" to true)
        val json = """{"distance":$total,"duration":${total / 25.0},"geometry":"${PolylineCodec.encode(poly, 6)}","legs":[{"steps":[
            {"maneuver":{"type":"depart","location":${loc(0.0)},"bearing_after":0},"name":"","ref":"I 80","mode":"driving","distance":2000.0,"duration":70.0,
             "intersections":[{"location":${loc(0.0)},"classes":["motorway"]}]},
            {"maneuver":{"type":"off ramp","modifier":"slight right","location":${loc(2000.0)},"bearing_before":0,"bearing_after":5},"name":"","destinations":"Example City","exits":"10","mode":"driving","distance":$gapM,"duration":20.0,
             "intersections":[{"location":${loc(2000.0)},"classes":["motorway"],"lanes":$gore}]},
            {"maneuver":{"type":"fork","modifier":"slight right","location":${loc(2000.0 + gapM)},"bearing_before":5,"bearing_after":10},"name":"","destinations":"Sample Town","mode":"driving","distance":2000.0,"duration":80.0,
             "intersections":[{"location":${loc(2000.0 + gapM)},"lanes":$split}]},
            {"maneuver":{"type":"arrive","location":${loc(total)}},"name":"","mode":"driving","distance":0.0,"duration":0.0,"intersections":[{"location":${loc(total)}}]}]}]}"""
        return RouteGeometry.parseOsrmRoute(Json.parseToJsonElement(json).jsonObject)!!
    }

    /** Every line the voice says on a drive down [r] at highway pace, one fix a second. */
    private fun drive(r: Route): List<String> {
        var state = NavState(stepIndex = 1, traveledM = 300.0)
        val out = ArrayList<String>()
        var m = 300.0
        while (m <= r.distanceMeters - 200.0) {
            val (next, events) = NavEngine.update(r, state, at(m), imperial = true, speedMps = 27.0, cornerQuiet = true)
            events.filterIsInstance<NavEvent.Speak>().forEach { out += it.text }
            state = next
            m += 27.0
        }
        return out
    }
}
