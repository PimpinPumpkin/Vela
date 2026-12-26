package app.vela.core.data.naming

import app.vela.core.config.Calibration
import app.vela.core.data.google.PolylineCodec
import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.RoadRename
import app.vela.core.model.Route
import app.vela.core.model.RouteLeg
import app.vela.core.model.StepHead
import app.vela.core.model.StepName
import app.vela.core.voice.SpokenScript
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Google's Latin names for the open router's streets in another script ([GoogleLatinNames]). The
 * Riyadh trip is `google_lines/world/riyadh-1`: its line, Google's steps as its `.names` file and
 * its block of `google.steps` have them, and the steps the hybrid and the tiles build on it.
 */
class GoogleLatinNamesTest {
    private val urubah = "طريق العروبة"
    private val fahdBranch = "طريق الملك فهد الفرعي"
    private val fahd = "طريق الملك فهد"
    private val olaya = "شارع العليا"

    private val riyadhLine: List<LatLng> = PolylineCodec.decode(
        javaClass.getResource("/google_lines/world/riyadh-1.txt")!!.readText().trim(),
    )

    // Google's steps for the trip (riyadh-1.names), at 260, 2154 and 2493 m along the line.
    private val google = listOf(
        StepName(LatLng(24.7126034, 46.6730067), "King Fahd Branch Rd", left = false),
        StepName(LatLng(24.727104, 46.6646622), "King Fahd Branch Rd", left = true, stays = true),
        StepName(LatLng(24.7245873, 46.6652977), null, left = false),
    )

    // Its departure, "Head toward Al Urubah Rd" (google.steps), and the point of every step.
    private val riyadhHead = listOf(StepHead(LatLng(24.7135845, 46.6752572), null, "Al Urubah Rd"))
    private val riyadhPoints = listOf(LatLng(24.7135845, 46.6752572)) + google.map { it.at }

    /** Google's route for the trip as the app reads it: its line and steps. */
    private fun googleRoute(heads: List<StepHead> = riyadhHead) =
        Route(riyadhLine, emptyList(), 2630.0, 312.0, null, stepNames = google, stepHeads = heads, stepPoints = riyadhPoints)

    private fun step(type: ManeuverType, road: String?, len: Double, renames: List<RoadRename> = emptyList()) =
        Maneuver(type, if (road == null) "$type" else "$type onto $road", LatLng(0.0, 0.0), len, len / 10.0, road = road, renames = renames)

    private fun route(line: List<LatLng>, vararg ms: Maneuver): Route =
        Route(line, listOf(RouteLeg(ms.sumOf { it.distanceMeters }, 0.0, null, ms.toList())), ms.sumOf { it.distanceMeters }, 0.0, null)

    /** The hybrid's steps on a phone: the open router's right turn at 342 m, the matched U-turn at 2142 m. */
    private fun hybrid(uturnRoad: String = fahdBranch) = route(
        riyadhLine,
        step(ManeuverType.DEPART, urubah, 342.0),
        step(ManeuverType.TURN_RIGHT, fahdBranch, 1800.0),
        step(ManeuverType.UTURN, uturnRoad, 342.0),
        step(ManeuverType.TURN_RIGHT, null, 145.0),
        step(ManeuverType.ARRIVE, null, 0.0),
    )

    /** A straight line north from Riyadh's center, [m] meters long. */
    private fun straight(m: Double): List<LatLng> = (0..(m / 10).toInt()).map { LatLng(24.70 + it * 10.0 / 111_195.0, 46.67) }

    private fun north(m: Double) = LatLng(24.70 + m / 111_195.0, 46.67)

    @Test fun `the turn onto the arabic street takes google's name and so does the departure`() {
        // Without Google's departure, only the turn pairs.
        assertEquals(mapOf(fahdBranch to "King Fahd Branch Rd"), GoogleLatinNames.pairs(hybrid(), google))
        // Google heads toward Al Urubah Rd from a stub it has no name for and turns right at 260 m,
        // the open router's first corner (342 m) put early: the first 222 m are one road.
        val pairs = GoogleLatinNames.pairs(hybrid(), google, riyadhHead, riyadhPoints)
        assertEquals(mapOf(urubah to "Al Urubah Rd", fahdBranch to "King Fahd Branch Rd"), pairs)
        val r = GoogleLatinNames.add(hybrid(), googleRoute())
        assertEquals(pairs, r.roadNamesLatin)
        assertEquals("DEPART onto Al Urubah Rd", SpokenScript.forDisplay(r.maneuvers[0].instruction, "en", r.roadNamesLatin))
        // What the phone and the car show: English for an English reader, Arabic for an Arabic one.
        val said = r.maneuvers[1].instruction
        assertEquals("TURN_RIGHT onto King Fahd Branch Rd", SpokenScript.forDisplay(said, "en", r.roadNamesLatin))
        assertEquals("TURN_RIGHT onto King Fahd Branch Rd", SpokenScript.forDisplay(said, "ru", r.roadNamesLatin))
        assertEquals(said, SpokenScript.forDisplay(said, "ar", r.roadNamesLatin))
        assertEquals(said, SpokenScript.forDisplay(said, "fa", r.roadNamesLatin))
    }

    @Test fun `the tiles' turn at the corner past google's slip lane pairs too`() {
        // tileStepCensus, strict: the right turn at 352 m, 92 m past Google's point; the rest bare.
        val tiles = route(
            riyadhLine,
            step(ManeuverType.DEPART, urubah, 352.0),
            step(ManeuverType.TURN_RIGHT, fahdBranch, 1832.0),
            step(ManeuverType.TURN_LEFT, null, 296.0),
            step(ManeuverType.TURN_RIGHT, null, 64.0),
            step(ManeuverType.TURN_LEFT, null, 92.0),
            step(ManeuverType.ARRIVE, null, 0.0),
        )
        assertEquals(mapOf(fahdBranch to "King Fahd Branch Rd"), GoogleLatinNames.pairs(tiles, google))
        assertEquals(mapOf(urubah to "Al Urubah Rd", fahdBranch to "King Fahd Branch Rd"), GoogleLatinNames.pairs(tiles, google, riyadhHead, riyadhPoints))
        // With the window cut to 60 m before the step, Google's point is too far back, and its
        // next step is no longer the departure's own corner.
        assertTrue(GoogleLatinNames.pairs(tiles, google, beforeM = 60.0).isEmpty())
        assertTrue(GoogleLatinNames.pairs(tiles, google, riyadhHead, riyadhPoints, beforeM = 60.0).isEmpty())
    }

    @Test fun `google staying on its road pairs only when the open router stays on it too`() {
        // The open router turns onto another street where Google says it stays on: not that street.
        assertEquals(mapOf(fahdBranch to "King Fahd Branch Rd"), GoogleLatinNames.pairs(hybrid(uturnRoad = fahd), google))
        // Without the right turn, the U-turn's street is what Google stays on.
        val only = route(riyadhLine, step(ManeuverType.DEPART, fahdBranch, 2142.0), step(ManeuverType.UTURN, fahdBranch, 487.0), step(ManeuverType.ARRIVE, null, 0.0))
        assertEquals(mapOf(fahdBranch to "King Fahd Branch Rd"), GoogleLatinNames.pairs(only, google))
    }

    @Test fun `the other side, a step past the window and a name in latin letters are left alone`() {
        val line = straight(1000.0)
        val g = listOf(StepName(north(300.0), "King Fahd Branch Rd", left = false))
        fun one(type: ManeuverType, at: Double, road: String) =
            route(line, step(ManeuverType.DEPART, urubah, at), step(type, road, 1000.0 - at), step(ManeuverType.ARRIVE, null, 0.0))
        assertTrue(GoogleLatinNames.pairs(one(ManeuverType.TURN_LEFT, 300.0, fahdBranch), g).isEmpty())
        assertEquals(1, GoogleLatinNames.pairs(one(ManeuverType.TURN_RIGHT, 300.0, fahdBranch), g).size)
        // Google's step 130 m before the turn, past BEFORE_M; and 50 m after it, past AFTER_M.
        assertTrue(GoogleLatinNames.pairs(one(ManeuverType.TURN_RIGHT, 430.0, fahdBranch), g).isEmpty())
        assertTrue(GoogleLatinNames.pairs(one(ManeuverType.TURN_RIGHT, 250.0, fahdBranch), g).isEmpty())
        assertEquals(1, GoogleLatinNames.pairs(one(ManeuverType.TURN_RIGHT, 410.0, fahdBranch), g).size)
        // A street the map already names in Latin letters: nothing to pair, the route as it was.
        val latin = one(ManeuverType.TURN_RIGHT, 300.0, "Anderson Road")
        assertTrue(GoogleLatinNames.pairs(latin, g).isEmpty())
        assertSame(latin, GoogleLatinNames.add(latin, Route(line, emptyList(), 1000.0, 100.0, null, stepNames = g)))
    }

    @Test fun `a bare turn at google's corner keeps google's name from a named turn further on`() {
        val line = straight(1000.0)
        val g = listOf(StepName(north(300.0), "King Fahd Branch Rd", left = false))
        val r = route(
            line,
            step(ManeuverType.DEPART, urubah, 300.0),
            step(ManeuverType.TURN_RIGHT, null, 90.0),
            step(ManeuverType.TURN_RIGHT, fahd, 610.0),
            step(ManeuverType.ARRIVE, null, 0.0),
        )
        assertTrue(GoogleLatinNames.pairs(r, g).isEmpty())
    }

    @Test fun `google's name in another script is no latin name`() {
        val line = straight(1000.0)
        val tokyo = route(line, step(ManeuverType.DEPART, "表参道", 400.0), step(ManeuverType.TURN_LEFT, "明治通り", 600.0), step(ManeuverType.ARRIVE, null, 0.0))
        assertTrue(GoogleLatinNames.pairs(tokyo, listOf(StepName(north(390.0), "明治通り", left = true))).isEmpty())
        assertEquals(mapOf("明治通り" to "Meiji Dori"), GoogleLatinNames.pairs(tokyo, listOf(StepName(north(390.0), "Meiji Dori", left = true))))
    }

    @Test fun `a local name google calls two things is left out`() {
        val line = straight(1000.0)
        val r = route(
            line,
            step(ManeuverType.DEPART, urubah, 300.0),
            step(ManeuverType.TURN_RIGHT, fahd, 400.0),
            step(ManeuverType.TURN_LEFT, fahd, 300.0),
            step(ManeuverType.ARRIVE, null, 0.0),
        )
        val g = listOf(StepName(north(300.0), "King Fahd Rd", left = false), StepName(north(700.0), "King Fahd Branch Rd", left = true))
        assertTrue(GoogleLatinNames.pairs(r, g).isEmpty())
        // The same name twice, with a different case, is one name.
        val same = listOf(StepName(north(300.0), "King Fahd Rd", left = false), StepName(north(700.0), "King Fahd RD", left = true))
        assertEquals(mapOf(fahd to "King Fahd Rd"), GoogleLatinNames.pairs(r, same))
    }

    @Test fun `a silent name change pairs with google's step where it happens`() {
        val line = straight(2000.0)
        val r = route(line, step(ManeuverType.DEPART, urubah, 2000.0, renames = listOf(RoadRename(1000.0, fahd, null))), step(ManeuverType.ARRIVE, null, 0.0))
        assertEquals(mapOf(fahd to "King Fahd Rd"), GoogleLatinNames.pairs(r, listOf(StepName(north(990.0), "King Fahd Rd", left = null))))
        // A turn of Google's there is not the road going on under a new name.
        assertTrue(GoogleLatinNames.pairs(r, listOf(StepName(north(990.0), "King Fahd Rd", left = true))).isEmpty())
    }

    @Test fun `the switch off leaves the route as it was and a name the route has keeps its form`() {
        val off = Calibration.DEFAULT.copy(tuning = mapOf("googleLatinNames" to 0.0))
        val r = hybrid()
        assertSame(r, GoogleLatinNames.add(r, googleRoute(), off))
        val had = r.copy(roadNamesLatin = mapOf(fahdBranch to "King Fahd Branch Road"))
        assertEquals(mapOf(fahdBranch to "King Fahd Branch Road", urubah to "Al Urubah Rd"), GoogleLatinNames.add(had, googleRoute()).roadNamesLatin)
        val both = r.copy(roadNamesLatin = mapOf(fahdBranch to "King Fahd Branch Road", urubah to "Al-Urubah Road"))
        assertSame(both, GoogleLatinNames.add(both, googleRoute()))
    }

    /** The open router departs on [first] for 600 m and turns right onto King Fahd Rd at Google's
     *  own corner, on a straight line 1000 m long. */
    private fun departs(first: String = olaya) =
        route(straight(1000.0), step(ManeuverType.DEPART, first, 600.0), step(ManeuverType.TURN_RIGHT, fahd, 400.0), step(ManeuverType.ARRIVE, null, 0.0))

    private val corner = StepName(north(600.0), "King Fahd Rd", left = false)

    @Test fun `the departure takes the name google gives the same stretch of line`() {
        val both = mapOf(olaya to "Olaya St", fahd to "King Fahd Rd")
        // Google starts on the street too.
        assertEquals(both, GoogleLatinNames.pairs(departs(), listOf(corner), listOf(StepHead(north(0.0), "Olaya St", null))))
        // Google heads toward it from a stub it has no name for, with no step before the corner.
        assertEquals(both, GoogleLatinNames.pairs(departs(), listOf(corner), listOf(StepHead(north(0.0), null, "Olaya St"))))
        // Google turns onto it 40 m out of a lot the open router does not have: the open router is
        // on it long past that point.
        val lot = listOf(StepName(north(40.0), "Olaya St", left = true), corner)
        assertEquals(both, GoogleLatinNames.pairs(departs(), lot, listOf(StepHead(north(0.0), null, "Olaya St"))))
        // A departure Google words nowhere near the line's start is not this one's.
        assertEquals(mapOf(fahd to "King Fahd Rd"), GoogleLatinNames.pairs(departs(), listOf(corner), listOf(StepHead(north(500.0), "Olaya St", null))))
    }

    @Test fun `a departure google starts on another named street pairs only by the line they share`() {
        val head = listOf(StepHead(north(0.0), "Al Urubah Rd", null))
        // Google is on Al Urubah Rd for 250 m and turns onto Olaya St where the open router goes on:
        // two names, each for more than 100 m of the departure, so it keeps its own.
        val g250 = listOf(StepName(north(250.0), "Olaya St", left = true), corner)
        assertEquals(mapOf(fahd to "King Fahd Rd"), GoogleLatinNames.pairs(departs(), g250, head))
        // On Al Urubah Rd for its first 60 m only: the 420 m after are Olaya St.
        val g60 = listOf(StepName(north(60.0), "Olaya St", left = true), corner)
        assertEquals(mapOf(olaya to "Olaya St", fahd to "King Fahd Rd"), GoogleLatinNames.pairs(departs(), g60, head))
        // "Head toward Olaya St", then "Turn left onto Olaya St" at the open router's own first
        // corner: the departure is on a street Google does not name, and the turn's street is Olaya St.
        val r = route(straight(1000.0), step(ManeuverType.DEPART, urubah, 300.0), step(ManeuverType.TURN_LEFT, olaya, 700.0), step(ManeuverType.ARRIVE, null, 0.0))
        val toward = listOf(StepHead(north(0.0), null, "Olaya St"))
        assertEquals(mapOf(olaya to "Olaya St"), GoogleLatinNames.pairs(r, listOf(StepName(north(300.0), "Olaya St", left = true)), toward))
        // The open router turns at 300 m where Google's next step is at 600 m: where along those
        // 600 m the line joins the street Google heads toward is not known.
        val early = route(straight(1000.0), step(ManeuverType.DEPART, urubah, 300.0), step(ManeuverType.TURN_RIGHT, olaya, 700.0), step(ManeuverType.ARRIVE, null, 0.0))
        assertTrue(GoogleLatinNames.pairs(early, listOf(corner), listOf(StepHead(north(0.0), null, "Al Urubah Rd"))).isEmpty())
    }

    @Test fun `a departure that shares too little line with google's street keeps its own name`() {
        // 200 m out, less the 120 m where Google may put the corner's turn early: 80 m.
        val short = route(straight(1000.0), step(ManeuverType.DEPART, olaya, 200.0), step(ManeuverType.TURN_RIGHT, fahd, 800.0), step(ManeuverType.ARRIVE, null, 0.0))
        val g = listOf(StepName(north(200.0), "King Fahd Rd", left = false))
        assertEquals(mapOf(fahd to "King Fahd Rd"), GoogleLatinNames.pairs(short, g, listOf(StepHead(north(0.0), "Olaya St", null))))
        // Google's turn 130 m before the open router's, past the turn window: 10 m of the
        // departure, which keeps its own name.
        val r = route(straight(1000.0), step(ManeuverType.DEPART, urubah, 430.0), step(ManeuverType.TURN_RIGHT, fahdBranch, 570.0), step(ManeuverType.ARRIVE, null, 0.0))
        assertTrue(GoogleLatinNames.pairs(r, listOf(StepName(north(300.0), "King Fahd Branch Rd", left = false))).isEmpty())
        // Riyadh with the dial above the 222 m its departure shares with Google's: the turn alone.
        val strict = Calibration.DEFAULT.copy(tuning = mapOf("googleLatinDepartM" to 250.0))
        assertEquals(mapOf(fahdBranch to "King Fahd Branch Rd"), GoogleLatinNames.add(hybrid(), googleRoute(), strict).roadNamesLatin)
    }

    @Test fun `a departure the map names in latin letters is left alone`() {
        val r = route(straight(1000.0), step(ManeuverType.DEPART, "Anderson Road", 600.0), step(ManeuverType.TURN_RIGHT, "Russell Boulevard", 400.0), step(ManeuverType.ARRIVE, null, 0.0))
        val g = Route(
            straight(1000.0), emptyList(), 1000.0, 100.0, null,
            stepNames = listOf(StepName(north(600.0), "Russell Blvd", left = false)), stepHeads = listOf(StepHead(north(0.0), "Anderson Rd", null)),
        )
        assertTrue(GoogleLatinNames.pairs(r, g.stepNames, g.stepHeads).isEmpty())
        assertSame(r, GoogleLatinNames.add(r, g))
    }
}
