package app.vela.core.replay

import app.vela.core.model.Lane
import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.Route
import app.vela.core.model.RouteLeg
import app.vela.core.nav.CardFace
import app.vela.core.nav.TurnCard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A trip file keeps what the card and the voice read off each step, and what the cards showed. */
class TripCardLinesTest {
    // Davis, a made-up street grid.
    private val lat = 38.5449
    private val lng0 = -121.7405
    private val step = 0.00032 // ~28 m of longitude here

    private val lanes = listOf(
        Lane(listOf("left"), true), Lane(listOf("left", "straight"), true, awayFromNext = false),
        Lane(listOf("straight"), false), Lane(listOf("straight", "slight right"), false, awayFromNext = true),
        Lane(emptyList(), false), Lane(listOf("merge_to_left", "odd one+|*~,;"), true),
    )

    private fun route(n: Int = 31): Route {
        val poly = (0 until n).map { LatLng(lat, lng0 + step * it) }
        val ms = listOf(
            Maneuver(ManeuverType.DEPART, "Head east on Fixture Rd", poly.first(), 28.0 * 10, 20.0, road = "Fixture Rd"),
            Maneuver(
                ManeuverType.TURN_LEFT, "Turn left onto Sample Ave", poly[10], 28.0 * 20, 40.0, road = "Sample Ave", ref = "CA 113",
                laneHint = "Use the left 2 lanes", lanes = lanes, lightsBeforeM = listOf(120.25, 260.0), lightAtTurn = true,
                stopsBeforeM = listOf(40.0), refHeading = "N", mayBeBanned = true,
            ),
            Maneuver(ManeuverType.ARRIVE, "Arrive at your destination, on the right", poly.last(), 0.0, 0.0, side = "right"),
        )
        return Route(poly, listOf(RouteLeg(28.0 * (n - 1), 60.0, null, ms)), 28.0 * (n - 1), 60.0, null)
    }

    private fun fix(i: Int) = "$lat,${lng0 + step * i},${1756700000000L + i * 1000},90.0,15.0,0,4.0,gps,0\n"

    @Test fun `a step's lanes, lights, stop signs and side read back`() {
        val r = route()
        val csv = "META,Davis,1756700000000,$lat,${lng0 + step * 30},3109\n" + TripLog.encodeRoute(r, "start") + fix(0) + fix(1)
        val back = TripLog.parse(csv).route!!.maneuvers
        assertEquals(r.maneuvers.size, back.size)
        val turn = back[1]
        assertEquals(lanes, turn.lanes)
        assertEquals(listOf(120.3, 260.0), turn.lightsBeforeM) // to a tenth of a meter
        assertTrue(turn.lightAtTurn)
        assertEquals(listOf(40.0), turn.stopsBeforeM)
        assertFalse(turn.stopAtTurn)
        assertEquals("N", turn.refHeading)
        assertEquals("CA 113 N", turn.shieldRef)
        assertEquals("Use the left 2 lanes", turn.laneHint)
        assertTrue(turn.mayBeBanned)
        assertEquals("Sample Ave", turn.road)
        assertEquals("right", back[2].side)
        // A step with nothing on it writes no trailing fields at all.
        val depart = csv.lines().first { it.startsWith("M,DEPART") }
        assertEquals(3, depart.count { it == '\t' })
        assertTrue(back[0].lanes.isEmpty() && back[0].lightsBeforeM.isEmpty() && !back[0].lightAtTurn && back[0].side == null && !back[0].mayBeBanned)
    }

    @Test fun `lanes and marks are written compactly`() {
        assertEquals("l*|l+s*|s|s+sr~|-|=merge_to_left+=odd%20one%2B%7C%2A%7E%2C%3B*", TripLog.encodeLanes(lanes))
        assertEquals("at;120.3;260.0", TripLog.encodeMarks(listOf(120.25, 260.0), true))
        assertEquals("", TripLog.encodeMarks(emptyList(), false))
        assertEquals(emptyList<Double>() to true, TripLog.decodeMarks("at"))
        assertEquals(emptyList<Lane>(), TripLog.decodeLanes(""))
        assertEquals(emptyList<Lane>(), TripLog.decodeLanes(null))
    }

    @Test fun `an older M line still reads, with none of the new fields`() {
        val old = "META,Davis,1756700000000,$lat,${lng0 + step * 30},3109\n" +
            "RP," + app.vela.core.data.google.PolylineCodec.encode(route().polyline) + "\n" +
            "RD,840.0,60.0,,start,steps=3\n" +
            "M,DEPART,$lat,$lng0,280.0,Head east on Fixture Rd\tFixture Rd\t\t20.0\n" +
            "M,TURN_LEFT,$lat,${lng0 + step * 10},560.0,Turn left onto Sample Ave, then right\n" +
            "M,ARRIVE,$lat,${lng0 + step * 30},0.0,Arrive at your destination\n" + fix(0) + fix(1)
        val p = TripLog.parse(old)
        val ms = p.route!!.maneuvers
        assertEquals(3, ms.size)
        assertEquals("Turn left onto Sample Ave, then right", ms[1].instruction)
        assertEquals("Sample Ave", ms[1].road) // from the words, as before
        assertTrue(ms.all { it.lanes.isEmpty() && it.lightsBeforeM.isEmpty() && it.stopsBeforeM.isEmpty() && it.side == null && it.laneHint == null })
        assertTrue(p.cards.isEmpty())
        assertEquals(2, p.points.size)
    }

    private fun face(step: Int = 1, words: String = "Sample Ave", flags: List<String> = emptyList(), then: String = "") = CardFace(
        CardFace.PHONE, step, ManeuverType.TURN_LEFT, "<0.4km", flags, words, listOf("Exit 4A", "CA 113 N"), "L|L+s|s|s+sr", then, "I 80",
    )

    @Test fun `a card line writes and reads back`() {
        val f = face(words = "Sample Ave, a comma | sub", then = "TURN_RIGHT Turn right onto Elm St")
        val line = "C,1756700002000," + TripLog.cardPayload(f)
        assertEquals("C,1756700002000,phone,1,TURN_LEFT,<0.4km,,Sample Ave, a comma | sub\tExit 4A;CA 113 N\tL|L+s|s|s+sr\tTURN_RIGHT Turn right onto Elm St\tI 80", line)
        val c = TripLog.parseCard(line, 0)!!
        assertEquals(f, c.face)
        assertEquals(1756700002000L, c.t)
        // Empty trailing fields are left off and read back empty.
        val bare = CardFace(CardFace.CAR, 0, ManeuverType.DEPART, "far", listOf("narrow", "lanesoff"), "Head east", emptyList(), "", "", "")
        val bareLine = "C,5," + TripLog.cardPayload(bare)
        assertEquals("C,5,car,0,DEPART,far,narrow;lanesoff,Head east", bareLine)
        assertEquals(bare, TripLog.parseCard(bareLine, 0)!!.face)
        assertNull(TripLog.parseCard("C,x,phone", 0))
    }

    @Test fun `cards belong to the block open when they were written, and old readers skip them`() {
        val r = route()
        val csv = "META,Davis,1756700000000,$lat,${lng0 + step * 30},3109\n" + TripLog.encodeRoute(r, "start") +
            fix(0) + "C,1756700000500," + TripLog.cardPayload(face(step = 0)) + "\n" + fix(1) +
            TripLog.encodeRoute(r, "reroute") + fix(2) + "C,1756700002500," + TripLog.cardPayload(face(step = 1)) + "\n" + fix(3)
        val p = TripLog.parse(csv)
        assertEquals(listOf(0, 1), p.cards.map { it.segment })
        assertEquals(listOf(0, 1), p.cards.map { it.face.step })
        assertEquals(4, p.points.size) // a card line is never a fix
        assertEquals(4, TripLog.stats(csv.lineSequence()).fixes)
    }

    @Test fun `a step update replaces the step for its block`() {
        val bare = route()
        val lit = bare.copy(
            legs = listOf(bare.legs[0].copy(maneuvers = bare.maneuvers.mapIndexed { i, m ->
                when (i) {
                    0 -> m.copy(lightsBeforeM = listOf(50.0))
                    2 -> m.copy(side = "left", instruction = "Arrive at your destination, on the left")
                    else -> m
                }
            })),
        )
        val ups = TripLog.stepUpdates(bare, lit)!!
        assertEquals(listOf("0", "2"), ups.map { it.substringBefore(',') })
        assertEquals(emptyList<String>(), TripLog.stepUpdates(lit, lit))
        assertNull("another set of steps", TripLog.stepUpdates(bare, bare.copy(legs = listOf(bare.legs[0].copy(maneuvers = bare.maneuvers.drop(1))))))
        val csv = "META,Davis,1756700000000,$lat,${lng0 + step * 30},3109\n" + TripLog.encodeRoute(bare, "start") + fix(0) +
            ups.joinToString("") { "MU,1756700000300,$it\n" } + fix(1)
        val p = TripLog.parse(csv)
        assertEquals(1, p.segments.size)
        val ms = p.route!!.maneuvers
        assertEquals(3, ms.size)
        assertEquals("left", ms[2].side)
        assertEquals("Arrive at your destination, on the left", ms[2].instruction)
        assertEquals(listOf(50.0), ms[0].lightsBeforeM)
        assertEquals("the step not updated reads as written", listOf(120.3, 260.0), ms[1].lightsBeforeM)
        // An update for a step the block does not have is left out.
        val stray = TripLog.parse(csv.replace("MU,1756700000300,2,", "MU,1756700000300,7,"))
        assertEquals("right", stray.route!!.maneuvers[2].side)
    }

    @Test fun `the bands`() {
        assertEquals("<30m", TripLog.band(0.0))
        assertEquals("<0.4km", TripLog.band(399.9))
        assertEquals("<0.8km", TripLog.band(400.0))
        assertEquals("far", TripLog.band(6400.0))
        assertEquals(TripLog.BANDS.size - 1, TripLog.bandIndex(1e9))
    }

    // ---- The card the phone builds ----

    @Test fun `the phone's card face says what the card shows`() {
        val m = route().maneuvers[1]
        val f = TurnCard.phoneFace(
            1, m.type, m.instruction, m.road, m.shieldRef, m.lanes, m.laneHint, "Turn right onto Elm St", ManeuverType.TURN_RIGHT, 300.0, "I 80",
            distanceM = 350.0, laneShow = TurnCard.laneShowM(15.0), previewing = false, offRoute = false, noSignal = false,
            track = false, banned = m.mayBeBanned, band = TripLog.band(350.0),
        )
        assertEquals("Sample Ave", f.words)
        assertEquals(listOf("CA 113 N"), f.signs)
        assertEquals("L|L+s|s|s+sr|s|SL+s", f.lanes)
        assertEquals("", f.then) // the lanes have the card's foot
        val noLanes = TurnCard.phoneFace(
            1, m.type, m.instruction, m.road, m.shieldRef, emptyList(), null, "Turn right onto Elm St", ManeuverType.TURN_RIGHT, 300.0, "I 80",
            distanceM = 300.0, laneShow = TurnCard.phoneLaneShowM(15.0, null), previewing = false, offRoute = false, noSignal = false,
            track = false, banned = false, band = TripLog.band(300.0),
        )
        assertEquals("TURN_RIGHT Turn right onto Elm St", noLanes.then)
        assertEquals("I 80", f.cur)
        assertEquals(listOf("banned"), f.flags)
        // Far out: no lanes and no "Then"; off the route: "Rerouting" and nothing else.
        val far = TurnCard.phoneFace(1, m.type, m.instruction, m.road, m.shieldRef, m.lanes, m.laneHint, "Turn right onto Elm St", ManeuverType.TURN_RIGHT, 300.0, null,
            2000.0, 800.0, false, false, false, false, false, "<3.2km")
        assertEquals("", far.lanes); assertEquals("", far.then)
        val off = TurnCard.phoneFace(1, m.type, m.instruction, m.road, m.shieldRef, m.lanes, m.laneHint, "Turn right onto Elm St", ManeuverType.TURN_RIGHT, 300.0, "I 80",
            100.0, 800.0, false, true, false, false, true, "<0.2km")
        assertEquals(listOf("rerouting"), off.flags)
        assertEquals("", off.words); assertTrue(off.signs.isEmpty()); assertEquals("", off.lanes); assertEquals("", off.cur)
        // A street named with a compass pair and a number has no badge.
        val nw = TurnCard.phoneFace(1, ManeuverType.TURN_LEFT, "Turn left onto NW 12th St", "NW 12th St", null, emptyList(), null, null, null, null, null,
            100.0, 800.0, false, false, false, false, false, "<0.2km")
        assertTrue(nw.signs.isEmpty())
        assertNotNull(nw.words)
        // An exit off the road being driven: its own ref is that road, so no shield for it.
        val exit = TurnCard.phoneFace(1, ManeuverType.RAMP_RIGHT, "Take exit 71 toward Mace Blvd", null, "I 80", emptyList(), null, null, null, null, "I 80",
            300.0, 800.0, false, false, false, false, false, "<0.4km")
        assertEquals(listOf("Exit 71"), exit.signs)
        assertEquals("I 80", exit.cur)
    }
}
