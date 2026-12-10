package app.vela.core.replay

import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.Route
import app.vela.core.model.RouteLeg
import app.vela.core.nav.CardFace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A shared trip keeps a card line only where it names nothing the trim took away, and an `MU`
 *  line only with its step; both still name the same step after the trim. Davis, made-up names. */
class TripScrubCardsTest {
    private val lat = 38.5449
    private val lng0 = -121.7405
    private val step = 0.00032 // ~28 m of longitude here
    private val t0 = 1756700000000L

    private fun at(i: Int) = LatLng(lat, lng0 + step * i)

    private val route: Route = run {
        val poly = (0 until 200).map { at(it) }
        Route(
            poly,
            listOf(
                RouteLeg(
                    5600.0, 300.0, null,
                    listOf(
                        Maneuver(ManeuverType.DEPART, "Head east on Home Street", poly[0], 2800.0, 150.0, road = "Home Street"),
                        Maneuver(ManeuverType.TURN_RIGHT, "Turn right onto Middle Road", poly[100], 280.0, 20.0, road = "Middle Road"),
                        Maneuver(ManeuverType.TURN_LEFT, "Turn left onto Last Avenue", poly[110], 2500.0, 130.0, road = "Last Avenue"),
                        Maneuver(ManeuverType.ARRIVE, "Arrive at 1451 W Covell Blvd", poly[199], 0.0, 0.0),
                    ),
                ),
            ),
            5600.0, 300.0, null,
        )
    }

    private fun card(step: Int, words: String, then: String = "") = CardFace(
        CardFace.PHONE, step, ManeuverType.TURN_RIGHT, "<0.4km", emptyList(), words, emptyList(), "", then, "",
    )

    private fun csv(): String = buildString {
        append("META,1451 W Covell Blvd,$t0,${at(199).lat},${at(199).lng},3109\n")
        append("C,$t0," + TripLog.cardPayload(card(0, "before any route")) + "\n")
        append(TripLog.encodeRoute(route, "start"))
        for (i in 0 until 200) {
            append("$lat,${lng0 + step * i},${t0 + i * 1000},90,15,0,4.0\n")
            when (i) {
                2 -> append("C,${t0 + 2_100}," + TripLog.cardPayload(card(0, "Home Street")) + "\n")
                50 -> {
                    append("C,${t0 + 50_100}," + TripLog.cardPayload(card(1, "Middle Road", then = "TURN_LEFT Turn left onto Last Avenue")) + "\n")
                    append("MU,${t0 + 50_200},1," + TripLog.stepPayload(route.maneuvers[1].copy(lightAtTurn = true)) + "\n")
                    append("MU,${t0 + 50_200},3," + TripLog.stepPayload(route.maneuvers[3].copy(side = "right")) + "\n")
                }
                105 -> {
                    append("C,${t0 + 105_100}," + TripLog.cardPayload(card(2, "Last Avenue", then = "ARRIVE Arrive at 1451 W Covell Blvd")) + "\n")
                    append("C,${t0 + 105_200}," + TripLog.cardPayload(card(2, "Last Avenue")) + "\n")
                }
                195 -> append("C,${t0 + 195_100}," + TripLog.cardPayload(card(3, "Arrive")) + "\n")
                // Cut short: dropped, never a crash.
                60 -> { append("C,${t0 + 60_100},phone,1\n"); append("C,${t0 + 60_200}\n"); append("MU,${t0 + 60_300},1\n") }
            }
        }
    }

    @Test fun `card lines go with the trimmed ends and keep naming their step`() {
        val r = TripScrub.scrub(csv(), radiusM = 400.0)!!
        val out = r.csv
        val cards = out.lines().filter { it.startsWith("C,") }
        // Kept: the card for the right turn (its "Then" step kept too) and the left turn's card
        // without a "Then" row. Dropped: the one before any route, the two inside the trimmed
        // ends, and the one whose "Then" row names the arrival.
        assertEquals(2, cards.size)
        val p = TripLog.parse(out)
        assertEquals(2, p.route!!.maneuvers.size) // the departure is gone, so every index moves down one
        assertEquals(listOf(0, 1), p.cards.map { it.face.step })
        assertEquals(listOf("Middle Road", "Last Avenue"), p.cards.map { it.face.words })
        assertEquals("Middle Road", p.route!!.maneuvers[p.cards[0].face.step].road)
        assertEquals("Last Avenue", p.route!!.maneuvers[p.cards[1].face.step].road)
        assertTrue("no card names the arrival", out.lines().none { it.startsWith("C,") && "Covell" in it })
        // Times are rebased with the rest of the file.
        val keptFrom = TripLog.parse(csv()).points.first { kotlin.math.abs(it.lng - lng0) * 111_320 * kotlin.math.cos(Math.toRadians(lat)) > 400.0 }.t
        assertEquals(t0 + 50_100 - keptFrom, p.cards[0].t)
    }

    @Test fun `a step update stays with its step`() {
        val out = TripScrub.scrub(csv(), radiusM = 400.0)!!.csv
        val ups = out.lines().filter { it.startsWith("MU,") }
        assertEquals(1, ups.size)
        assertEquals("0", ups[0].split(',')[2]) // the right turn, after the departure was trimmed
        val p = TripLog.parse(out)
        assertTrue(p.route!!.maneuvers[0].lightAtTurn)
        assertTrue("the arrival's update went with the arrival", out.lines().none { it.startsWith("MU,") && "Covell" in it })
    }
}
