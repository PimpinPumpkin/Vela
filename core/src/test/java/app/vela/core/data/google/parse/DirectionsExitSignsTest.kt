package app.vela.core.data.google.parse

import app.vela.core.model.ExitSign
import app.vela.core.model.LatLng
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Google's exits read off its directions reply, in the shape calibrated 2026-11-14. */
class DirectionsExitSignsTest {
    private fun arr(vararg e: JsonElement?) = JsonArray(e.map { it ?: JsonNull })
    private fun n(v: Number) = JsonPrimitive(v)
    private fun s(v: String) = JsonPrimitive(v)

    /** Steps as the reply carries them; in [text] a name is between `[` `]`, as the reply flags it. */
    private fun steps(vararg st: Triple<String, LatLng, String?>): List<ExitSign> =
        DirectionsParser.exitSigns(arr(arr(*st.map { (t, at, icon) -> stepOf(t, at, icon) }.toTypedArray())))

    /** `[7][2]` the point, `[14]` the parts; the icon in the array the step heads. */
    private fun stepOf(text: String, at: LatLng, icon: String?): JsonArray {
        val parts = ArrayList<JsonArray>()
        Regex("\\[([^\\]]*)\\]|([^\\[]+)").findAll(text).forEach { m ->
            val name = m.groups[1]?.value
            parts += if (name != null) arr(n(2), arr(s(name), n(1))) else arr(n(2), arr(s(m.groups[2]!!.value)))
        }
        val st = arr(
            n(0), s(""), arr(n(500), s("0.3 mi"), n(1)), arr(n(30), s("30 sec")), null, null, null,
            arr(arr(arr(n(2612.0), n(at.lng), n(at.lat))), arr(), arr(null, null, n(at.lat), n(at.lng))),
            null, null, null, null, null, null, JsonArray(parts),
        )
        return arr(st, null, arr(s("//maps.gstatic.com/tactile/directions/text_mode/maneuvers-2x.png"), icon?.let { s("dir-tt $it") }))
    }

    private val a = LatLng(38.5700, -121.5146)
    private val b = LatLng(38.5804, -121.5048)

    @Test fun everyStepGivesItsPoint() {
        // A plain step, an exit and a keep with no name: all three are Google's steps.
        val route = arr(arr(
            stepOf("Head [east] on [F St]", a, null),
            stepOf("Take exit [519B] toward [Downtown]", b, "dir-tt-ramp-right"),
            stepOf("Keep [left]", LatLng(38.5900, -121.4900), null),
        ))
        assertEquals(listOf(a, b, LatLng(38.5900, -121.4900)), DirectionsParser.stepPoints(route))
    }

    @Test fun anExitGivesItsNumberItsSignsAndItsSide() {
        val signs = steps(
            Triple("Take exit [4A] to merge onto [I-5 N] toward [Redding]", a, "dir-tt-ramp-right"),
            Triple("Use the right lane to take exit [519B] for [J St] toward [Downtown]", b, "dir-tt-ramp-right"),
        )
        assertEquals(listOf(ExitSign(a, "4A", "I-5 N: Redding", false), ExitSign(b, "519B", "J St, Downtown", false)), signs)
    }

    @Test fun aSignSplitIntoPartsIsOneSignAndOneThatRepeatsTheNumberIsDropped() {
        val sign = steps(Triple("Take exit [147] toward [147]/[Bush Intercont]['][l Arpt]/[Will Clayton Pkwy]", a, "dir-tt-ramp-right")).single()
        assertEquals("147", sign.number)
        assertEquals("Bush Intercont'l Arpt, Will Clayton Pkwy", sign.dest)
    }

    @Test fun anExitByItsSignAMotorwayJunctionAndAHighwayToHighwayRampAreExits() {
        val named = steps(Triple("Take the [Jackson Gap St] exit toward [Rental Car Return]", a, "dir-tt-ramp-right")).single()
        assertEquals(ExitSign(a, null, "Jackson Gap St, Rental Car Return", false), named)
        val junction = steps(Triple("At junction [4], Use the left lane to exit toward [Heathrow Airport]", a, "dir-tt-ramp-left")).single()
        assertEquals(ExitSign(a, "4", "Heathrow Airport", true), junction)
        // No exit word, but the icon is a ramp off the road.
        val ramp = steps(Triple("Use the right 3 lanes to merge onto [I-105 W] toward [Lax Arpt]", a, "dir-tt-ramp-right")).single()
        assertEquals(ExitSign(a, null, "I-105 W: Lax Arpt", false), ramp)
        // An exit word and no icon: the side is not known.
        assertEquals(ExitSign(a, null, "Airport", null), steps(Triple("Use the middle lane to take the exit toward [Airport]", a, null)).single())
    }

    @Test fun turnsRampsOntoAHighwayAndRoundaboutsAreNoExits() {
        val none = steps(
            Triple("Turn [left] onto [Richards Blvd]", a, "dir-tt-turn-left"),
            Triple("Use the left 2 lanes to turn [left] to merge onto [I-80 E] toward [Sacramento]", a, "dir-tt-merge"),
            Triple("At [Hogarth Roundabout], take the [2nd] exit onto [Hogarth Ln]/[A4]", a, "dir-tt-roundabout-left"),
            Triple("Keep [left] to continue on [US-50 E], follow signs for [Sacramento]", a, "dir-tt-turn-left"),
        )
        assertTrue(none.toString(), none.isEmpty())
    }

    @Test fun aRoundaboutNamedForItsPlaceAndTheWayOutOfAParkingLotAreNoExits() {
        // Steps of the captured world lines (google_lines/world): the junction's name says no
        // "roundabout", and the way out of a lot says "exit".
        val texts = arrayOf(
            Triple("At [Gatwick Interchange], take the [2nd] exit onto [M23] heading to [Gatwick Arpt]/[Redhill]/[A23]", a, null),
            Triple("At [Prins Bernhardplein], take the [1st] exit onto [Wibautstraat]/[S112]", a, null),
            Triple("Exit the parking lot toward [West St]", a, null),
        )
        assertTrue(steps(*texts).toString(), steps(*texts).isEmpty())
        // A UK junction still is one.
        assertEquals("7", steps(Triple("At junction [7], take the [M6(N)] exit to [Birmingham(C&N)]", b, "dir-tt-ramp-left")).single().number)
        // Switched off, only a step that says "roundabout" is left out, as before.
        app.vela.core.config.TuneOverride.reader = { k -> if (k == "googleRingNotExit") 0.0 else null }
        try { assertEquals(3, steps(*texts).size) } finally { app.vela.core.config.TuneOverride.reader = null }
    }

    private fun names(vararg st: Triple<String, LatLng, String?>): List<app.vela.core.model.StepName> =
        DirectionsParser.stepNames(arr(arr(*st.map { (t, at, icon) -> stepOf(t, at, icon) }.toTypedArray())))

    @Test fun everyStepGivesTheStreetItGoesOntoAndItsSide() {
        val steps = names(
            Triple("Head toward [I St]", a, null),
            Triple("Turn [right] onto [E 8th St]", a, "dir-tt-turn-right"),
            Triple("[L St] turns [left] and becomes [2nd St]", b, null),
            Triple("Turn [left] to stay on [Country Club Dr]", a, null),
            Triple("Continue onto [King St]", b, null),
            Triple("Keep [right] at the fork", a, null),
        )
        assertEquals(
            listOf(
                app.vela.core.model.StepName(a, "E 8th St", false),
                app.vela.core.model.StepName(b, "2nd St", true),
                app.vela.core.model.StepName(a, "Country Club Dr", true, stays = true),
                app.vela.core.model.StepName(b, "King St", null),
                app.vela.core.model.StepName(a, null, false, app.vela.core.model.StepKind.KEEP),
            ),
            steps,
        )
    }

    /** Google's departures: the street after " on " is the one it starts on, the one after
     *  "toward " where it heads; one that names neither, and every other step, is none. */
    @Test fun aDepartureGivesTheStreetItStartsOnAndTheOneItHeadsToward() {
        val heads = DirectionsParser.stepHeads(arr(arr(*listOf(
            Triple("Head [northwest] on [Corballis Rd S]", a, null),
            Triple("Head toward [Al Urubah Rd]", b, null),
            Triple("Head [north] on [Anderson Rd] toward [W 8th St]", a, null),
            Triple("Head [west]", b, null),
            Triple("Turn [right] onto [E 8th St]", a, "dir-tt-turn-right"),
            Triple("Continue on [I St] toward [Capitol Mall]", b, null),
        ).map { (t, at, icon) -> stepOf(t, at, icon) }.toTypedArray())))
        assertEquals(
            listOf(
                app.vela.core.model.StepHead(a, "Corballis Rd S", null),
                app.vela.core.model.StepHead(b, null, "Al Urubah Rd"),
                app.vela.core.model.StepHead(a, "Anderson Rd", "W 8th St"),
            ),
            heads,
        )
    }

    /** What a step does, from its words: a keep, a slight turn or a ramp, and whether it stays on
     *  the road. A road's own name does not count ("Ramp Rd"). */
    @Test fun aStepsWordsSayWhetherItIsAKeepASlightTurnOrARamp() {
        val k = app.vela.core.model.StepKind.KEEP
        val sl = app.vela.core.model.StepKind.SLIGHT
        val steps = names(
            Triple("Use the right 2 lanes to turn slightly [right] onto [US-50 E] (signs for [Placerville])", a, null),
            Triple("Keep [left] to continue on [I-5 N], follow signs for [Redding]", b, null),
            Triple("Keep [right] to stay on [I-80 W]", a, null),
            Triple("Slight [left] onto the [Jibboom St] ramp", b, null),
            Triple("Turn [right] onto the ramp to [I-80 W]", a, null),
            Triple("Turn [right] onto [Ramp Rd]", b, null),
        )
        assertEquals(
            listOf(sl to false, k to false, k to true, sl to false, app.vela.core.model.StepKind.RAMP to false, null to false),
            steps.map { it.kind to it.stays },
        )
        assertEquals(listOf(false, true, false, true, false, false), steps.map { it.left })
    }
}
