package app.vela.core.replay

import app.vela.core.i18n.NavStringsRegistry
import app.vela.core.model.Lane
import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.Route
import app.vela.core.model.RouteLeg
import app.vela.core.model.distanceTo
import app.vela.core.nav.CardFace
import app.vela.core.nav.TurnCard
import app.vela.core.util.RoadNameShort
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Locale

/**
 * The drive replay over a made-up drive in Davis that has card lines: the recorded lanes and the
 * light at the turn come back as the voice's lines, and the cards today's code shows are compared
 * with the recorded ones. No real trip: the names are invented.
 */
class DriveReplayCardsTest {
    @Before fun english() = NavStringsRegistry.setLocale(Locale.ENGLISH)

    private val lat0 = 38.5449
    private val lng0 = -121.7405
    private val dLng = 0.00032 // ~28 m east
    private val dLat = 0.00025 // ~28 m north
    private val t0 = 1756700000000L

    // East 30 vertices along Fixture Rd, a left turn at a light onto Sample Ave and north 30, a
    // right turn onto Test Ct from the right two lanes and east 20.
    private val poly: List<LatLng> = (0..30).map { LatLng(lat0, lng0 + dLng * it) } +
        (1..30).map { LatLng(lat0 + dLat * it, lng0 + dLng * 30) } +
        (1..20).map { LatLng(lat0 + dLat * 30, lng0 + dLng * (30 + it)) }
    private val cum: DoubleArray = DoubleArray(poly.size).also { c -> for (i in 1 until poly.size) c[i] = c[i - 1] + poly[i - 1].distanceTo(poly[i]) }

    private val lanes = listOf(Lane(listOf("left"), true), Lane(listOf("left"), true), Lane(listOf("straight"), false), Lane(listOf("straight", "right"), false))

    private val steps = listOf(
        Maneuver(ManeuverType.DEPART, "Head east on Fixture Rd", poly[0], cum[30], 70.0, road = "Fixture Rd"),
        Maneuver(ManeuverType.TURN_LEFT, "Turn left onto Sample Ave", poly[30], cum[60] - cum[30], 70.0, road = "Sample Ave", ref = "CA 113", lanes = lanes, lightAtTurn = true),
        Maneuver(
            ManeuverType.TURN_RIGHT, "Turn right onto Test Ct", poly[60], cum[80] - cum[60], 45.0, road = "Test Ct",
            lanes = listOf(Lane(listOf("straight"), false), Lane(listOf("straight", "right"), true), Lane(listOf("right"), true)),
        ),
        Maneuver(ManeuverType.ARRIVE, "Arrive at your destination", poly.last(), 0.0, 0.0, side = "right"),
    )
    private val route = Route(poly, listOf(RouteLeg(cum.last(), 185.0, null, steps)), cum.last(), 185.0, null)

    private val speed = 12.0

    private fun pointAt(s: Double): Pair<LatLng, Double> {
        val d = s.coerceIn(0.0, cum.last())
        var i = 1
        while (i < cum.size - 1 && cum[i] < d) i++
        val f = ((d - cum[i - 1]) / (cum[i] - cum[i - 1])).coerceIn(0.0, 1.0)
        val a = poly[i - 1]; val b = poly[i]
        val bearing = if (b.lat > a.lat + 1e-9) 0.0 else 90.0
        return LatLng(a.lat + (b.lat - a.lat) * f, a.lng + (b.lng - a.lng) * f) to bearing
    }

    /** When the car is [d] meters short of the left turn. */
    private fun before(d: Double): Long = t0 + ((cum[30] - d) / speed * 1000).toLong()

    /** The card the phone shows at the left turn, [d] meters before it. */
    private fun turnCard(d: Double, signs: List<String>? = null): CardFace {
        val m = steps[1]
        val f = TurnCard.phoneFace(
            1, m.type, RoadNameShort.inText(m.instruction, m.road), RoadNameShort.shorten(m.road!!), m.shieldRef, m.lanes, m.laneHint,
            RoadNameShort.inText(steps[2].instruction, steps[2].road), steps[2].type, m.distanceMeters, null, d, TurnCard.laneShowM(speed),
            previewing = false, offRoute = false, noSignal = false, track = false, banned = false, band = TripLog.band(d),
        )
        return if (signs == null) f else f.copy(signs = signs)
    }

    private fun trip(cards: List<Pair<Long, CardFace>>): String = buildString {
        append("META,Fixture,$t0,${poly.last().lat},${poly.last().lng},3109\n")
        append("K,$t0," + TripLog.routingNote(true, false, false, false, true, true, "DRIVE") + "\n")
        append(TripLog.encodeRoute(route, "start"))
        val pending = cards.sortedBy { it.first }.toMutableList()
        var k = 0
        while (true) {
            val s = speed * k
            val t = t0 + 1000L * k
            while (pending.isNotEmpty() && pending.first().first <= t) {
                val (ct, f) = pending.removeAt(0)
                append("C,$ct," + TripLog.cardPayload(f) + "\n")
            }
            val (p, b) = pointAt(s)
            append("${p.lat},${p.lng},$t,$b,$speed,0,4.0,gps,0\n")
            append("N,${t + 5}," + TripLog.inputPayload('f', 5, p, speed, 4.0, b) + "\n")
            if (s >= cum.last()) break
            k++
        }
    }

    private fun summary(text: String): List<String> {
        val r = DriveReplay.run(DriveReplay.Trip("fixture", text))
        assertEquals(null, r.error)
        return r.lines
    }

    @Test fun `the recorded marks come back as the voice's lines`() {
        val lines = summary(trip(emptyList()))
        val text = lines.joinToString("\n")
        assertTrue(text, lines.any { it.contains("s1 TURN_LEFT \"Turn left onto R2\" R2 {SR 3d}") && it.endsWith("lanes l*|l*|s|s+r lights at+0") })
        assertTrue(text, lines.any { it.contains("s2 TURN_RIGHT \"Turn right onto R3\"") && it.endsWith("lanes s|s+r*|r*") })
        // The light at the left turn and the right two lanes, from the recorded marks.
        assertTrue(text, lines.any { it.contains("\"At the light, turn left onto R2\"") })
        assertTrue(text, lines.any { it.contains("right 2 lanes", ignoreCase = true) })
        val totals = lines.first { it.trimStart().startsWith("totals:") }
        assertTrue(totals, Regex("lane lines [1-9]\\d* now").containsMatchIn(totals))
        assertTrue(totals, Regex("light and stop-sign lines [1-9]\\d* now").containsMatchIn(totals))
        // No card lines in the file: no card section, as an older file reads.
        assertTrue(lines.none { it.trimStart().startsWith("cards:") || it.trimStart().startsWith("card ") })
    }

    @Test fun `cards are compared with today's`() {
        // Two cards the phone would show at the left turn, one swiped ahead to the arrival, and one
        // card whose badge today's code would not draw.
        val near = turnCard(150.0)
        val mid = turnCard(350.0)
        val wrong = turnCard(60.0, signs = listOf("NW 12"))
        val approach = steps[2].distanceMeters
        val preview = TurnCard.phoneFace(
            3, ManeuverType.ARRIVE, "Arrive at your destination", null, null, emptyList(), null, null, null, null, null,
            approach, TurnCard.LANE_SHOW_M, previewing = true, offRoute = false, noSignal = false, track = false,
            banned = false, band = TripLog.band(approach),
        )
        val lines = summary(trip(listOf(t0 + 2_000 to preview, before(350.0) to mid, before(150.0) to near, before(60.0) to wrong)))
        val text = lines.joinToString("\n")
        val totals = lines.first { it.trimStart().startsWith("cards:") }
        assertTrue(text, totals.contains("3 recorded, 2 the same"))
        assertTrue(text, totals.contains("swiped ahead 1, 1 the same"))
        assertTrue(text, lines.contains("    card s1 TURN_LEFT <0.4km \"R2\" signs {SR 3d} lanes L|L|s|s+r ="))
        assertTrue(text, lines.contains("    card s1 TURN_LEFT <0.2km \"R2\" signs {SR 3d} lanes L|L|s|s+r ="))
        // Today's card where the drive drew the wrong badge is new, and the recorded one is listed.
        assertTrue(text, lines.contains("    card s1 TURN_LEFT <0.1km \"R2\" signs {SR 3d} lanes L|L|s|s+r +"))
        assertTrue(text, lines.contains("    recorded card only s1 TURN_LEFT <0.1km \"R2\" signs {SR 2d} lanes L|L|s|s+r"))
        assertTrue(text, lines.contains("    preview s3 ARRIVE <0.8km [preview] \"Arrive at your destination\" ="))
        // The right turn's "Then"-less card at the light, and the light said there.
        assertTrue(text, lines.any { it.startsWith("    card s2 TURN_RIGHT") && it.contains("\"R3\"") })
    }

    @Test fun `the car's cards are compared while the car showed one`() {
        val m = steps[1]
        val car = TurnCard.carFace(1, m, steps[2], 150.0, narrow = false, lanesOn = true, paused = false, band = TripLog.band(150.0))
        val lines = summary(trip(listOf(before(150.0) to car)))
        val text = lines.joinToString("\n")
        assertTrue(text, lines.contains("    car card s1 TURN_LEFT <0.2km \"Turn left onto R2\" lanes L|L|s|s+r ="))
        val totals = lines.first { it.trimStart().startsWith("cards:") }
        assertTrue(text, Regex("car \\d+ now, 1 recorded, 1 the same").containsMatchIn(totals))
    }
}
