package app.vela.core.data.naming

import app.vela.core.config.Calibration
import app.vela.core.data.google.PolylineCodec
import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.RoadRename
import app.vela.core.model.Route
import app.vela.core.model.RouteLeg
import app.vela.core.model.StepName
import app.vela.core.voice.SpokenScript
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Google's Latin names for the open router's streets in another script ([GoogleLatinNames]). The
 * Riyadh trip is `google_lines/world/riyadh-1`: its line, Google's steps as its `.names` file has
 * them, and the steps the hybrid and the tiles build on it.
 */
class GoogleLatinNamesTest {
    private val urubah = "طريق العروبة"
    private val fahdBranch = "طريق الملك فهد الفرعي"
    private val fahd = "طريق الملك فهد"

    private val riyadhLine: List<LatLng> = PolylineCodec.decode(
        javaClass.getResource("/google_lines/world/riyadh-1.txt")!!.readText().trim(),
    )

    // Google's steps for the trip (riyadh-1.names), at 260, 2154 and 2493 m along the line.
    private val google = listOf(
        StepName(LatLng(24.7126034, 46.6730067), "King Fahd Branch Rd", left = false),
        StepName(LatLng(24.727104, 46.6646622), "King Fahd Branch Rd", left = true, stays = true),
        StepName(LatLng(24.7245873, 46.6652977), null, left = false),
    )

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

    @Test fun `the turn onto the arabic street takes google's name and the departure keeps its own`() {
        val pairs = GoogleLatinNames.pairs(hybrid(), google)
        assertEquals(mapOf(fahdBranch to "King Fahd Branch Rd"), pairs)
        val r = GoogleLatinNames.add(hybrid(), google)
        assertEquals(pairs, r.roadNamesLatin)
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
        // With the window cut to 60 m before the step, Google's point is too far back.
        assertTrue(GoogleLatinNames.pairs(tiles, google, beforeM = 60.0).isEmpty())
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
        assertSame(latin, GoogleLatinNames.add(latin, g))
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
        assertSame(r, GoogleLatinNames.add(r, google, off))
        val had = r.copy(roadNamesLatin = mapOf(fahdBranch to "King Fahd Branch Road"))
        assertSame(had, GoogleLatinNames.add(had, google))
    }
}
