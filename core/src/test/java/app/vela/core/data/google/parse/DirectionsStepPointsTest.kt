package app.vela.core.data.google.parse

import app.vela.core.config.TuneOverride
import app.vela.core.model.LatLng
import app.vela.core.model.ManeuverType
import app.vela.core.model.distanceTo
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Google's own short step list, as a drive on it gets it (`GOOGLE_ABBREVIATED`): each step at the
 * point its own step array carries, a start before the first and an arrival at the end. A
 * Sacramento freeway line, straight east for 8.7 km, whose step meters do not add up to it.
 */
class DirectionsStepPointsTest {
    @After fun noOverride() { TuneOverride.reader = null }

    private fun arr(vararg e: JsonElement?) = JsonArray(e.map { it ?: JsonNull })
    private fun n(v: Number) = JsonPrimitive(v)
    private fun s(v: String) = JsonPrimitive(v)

    private val line = (0..100).map { LatLng(38.5700, -121.5600 + it * 0.001) }
    private fun eastAt(lng: Double) = LatLng(38.5700, lng)

    /** A step array: the markup at `[1]`, the point at `[7][2]`, the instruction parts at `[14]`. */
    private fun step(markup: String, at: LatLng) = arr(
        n(0), s(markup), arr(n(500), s("0.3 mi"), n(1)), arr(n(30), s("30 sec")), null, null, null,
        arr(arr(), arr(), arr(null, null, n(at.lat), n(at.lng))),
        null, null, null, null, null, null, arr(arr(n(2), arr(s("step")))),
    )

    /** A step as the reply carries it: first in an array whose other parts hold its [icon]. */
    private fun withIcon(st: JsonArray, icon: String? = null) =
        arr(st, null, arr(s("//maps.gstatic.com/tactile/directions/text_mode/maneuvers-2x.png"), icon?.let { s("dir-tt $it") }))

    private fun reply(vararg steps: JsonArray): JsonElement {
        val summary = arr(null, null, arr(n(8700)), arr(n(420)))
        val route = arr(summary, null, null, null, null, null, arr(*steps.map { if (it.size > 14) withIcon(it) else it }.toTypedArray()))
        var la = 0L; var ln = 0L
        val lat = line.map { p -> val v = Math.round(p.lat * 1e7); (v - la).also { la = v } }
        val lng = line.map { p -> val v = Math.round(p.lng * 1e7); (v - ln).also { ln = v } }
        val geom = arr(JsonArray(lat.map { n(it) }), JsonArray(lng.map { n(it) }))
        return arr(arr(null, arr(route), null, null, null, null, null, arr(geom)))
    }

    private val merge = "<step maneuver='MERGE' meters='900'>Merge onto <roadlist><road>US-50 E</road></roadlist></step>"
    private val keep = "<step maneuver='TURN' meters='9000'>Keep <turn side='LEFT' type='KEEP'>left</turn> to continue on <roadlist><road>US-50 E</road></roadlist></step>"
    private val slight = "<step maneuver='TURN' meters='300'>Turn <turn side='RIGHT' type='SLIGHT'>slightly right</turn> onto <roadlist><road>CA-99 S</road></roadlist></step>"

    private fun along(p: LatLng) = line.first().distanceTo(p)

    @Test fun eachStepIsAtItsOwnPointBetweenAStartAndAnArrival() {
        val ms = DirectionsParser.parse(reply(step(merge, eastAt(-121.5500)), step(keep, eastAt(-121.5000)), step(slight, eastAt(-121.4800)))).single().maneuvers
        assertEquals(listOf(ManeuverType.DEPART, ManeuverType.MERGE, ManeuverType.KEEP_LEFT, ManeuverType.SLIGHT_RIGHT, ManeuverType.ARRIVE), ms.map { it.type })
        assertEquals(along(eastAt(-121.5500)), along(ms[1].location), 1.0)
        assertEquals(along(eastAt(-121.5000)), along(ms[2].location), 1.0)
        // The list's last step is a turn 1.7 km before the end: it stays there, and the trip ends
        // at an arrival of its own.
        assertEquals(along(eastAt(-121.4800)), along(ms[3].location), 1.0)
        assertTrue(line.last().distanceTo(ms[3].location) > 1500.0)
        assertTrue(line.last().distanceTo(ms[4].location) < 1.0)
        // Each step's distance is the line to the next, so the list adds up to the line.
        assertEquals(along(ms[2].location) - along(ms[1].location), ms[1].distanceMeters, 1.0)
        assertEquals(along(line.last()), ms.sumOf { it.distanceMeters }, 2.0)
    }

    @Test fun aStepWithNoPointGoesByItsShareBetweenItsNeighbors() {
        val placed = DirectionsParser.placeAtPoints(
            listOf(
                DirectionsParser.parseStep(merge) to eastAt(-121.5500),
                DirectionsParser.parseStep(keep) to null,
                DirectionsParser.parseStep(slight) to eastAt(-121.4800),
            ),
            line,
        )!!
        // 900 of 10200 step meters in is 9% of the line, short of the merge's point: it is kept
        // after the merge and before the slight right.
        val keepAt = along(placed[2].location)
        assertTrue("between the merge and the slight right, was $keepAt", keepAt >= along(placed[1].location) - 1.0 && keepAt <= along(placed[3].location))
        assertEquals(listOf(ManeuverType.DEPART, ManeuverType.ARRIVE), listOf(placed.first().type, placed.last().type))
    }

    @Test fun withTheSwitchOffTheStepsGoByTheirMetersAsBefore() {
        TuneOverride.reader = { key -> if (key == "googleStepPoints") 0.0 else null }
        val ms = DirectionsParser.parse(reply(step(merge, eastAt(-121.5500)), step(keep, eastAt(-121.5000)), step(slight, eastAt(-121.4800)))).single().maneuvers
        assertEquals(3, ms.size)
        assertTrue(line.last().distanceTo(ms.last().location) < 1.0)
    }

    /** Google marks a keep `<turn type='KEEP'>`, and an exit's markup often gives no side at all:
     *  the side is its ramp icon's. */
    @Test fun aKeepIsAKeepAndAnExitTakesTheSideOfItsRampIcon() {
        val exit = "<step maneuver='OFF_RAMP' meters='400'>Take exit <exit>519B</exit> toward <roadlist><road>Downtown</road></roadlist></step>"
        val ms = DirectionsParser.parse(reply(withIcon(step(exit, eastAt(-121.5500)), "dir-tt-ramp-right"), withIcon(step(keep, eastAt(-121.5000))))).single().maneuvers
        assertEquals(listOf(ManeuverType.DEPART, ManeuverType.RAMP_RIGHT, ManeuverType.KEEP_LEFT, ManeuverType.ARRIVE), ms.map { it.type })
        // With no icon there is no side to give it.
        assertEquals(ManeuverType.MERGE, DirectionsParser.parseStep(exit).type)
    }
}
