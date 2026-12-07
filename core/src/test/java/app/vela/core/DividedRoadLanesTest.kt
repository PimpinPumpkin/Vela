package app.vela.core

import app.vela.core.data.RouteGeometry
import app.vela.core.data.google.PolylineCodec
import app.vela.core.model.LaneSide
import app.vela.core.model.LatLng
import app.vela.core.model.laneGuidance
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * A left turn across a divided road: OSRM puts the step where the car crosses the first
 * carriageway, with every lane valid there, and the turn's own lanes at the second one a few
 * meters on. Davis fixture: south on Anderson Road, left onto Covell Boulevard.
 */
class DividedRoadLanesTest {
    private val lat = 38.5610
    private val lng = -121.7470
    private fun south(m: Double) = LatLng(lat - m / 111_320.0, lng)

    private fun lanes(vararg l: Pair<String, Boolean>): String =
        l.joinToString(",", "[", "]") { (ind, ok) -> """{"indications":[${ind.split('/').joinToString(",") { "\"$it\"" }}],"valid":$ok}""" }

    private fun route(firstLanes: String, secondAtM: Double, secondLanes: String, pastTurn: Boolean = false): app.vela.core.model.Route {
        val turn = south(400.0)
        // The second junction straight on across the median, or on the road turned onto (east).
        val second = if (pastTurn) LatLng(turn.lat, turn.lng + secondAtM / (111_320.0 * Math.cos(Math.toRadians(lat)))) else south(400.0 + secondAtM)
        val poly = listOf(south(0.0), turn, south(400.0 + secondAtM), LatLng(turn.lat, turn.lng + 0.005))
        fun ix(p: LatLng, l: String) = """{"location":[${p.lng},${p.lat}],"bearings":[0,90,180,270],"entry":[false,true,true,false],"lanes":$l}"""
        val json = """{"distance":900.0,"duration":90.0,"geometry":"${PolylineCodec.encode(poly, 6)}","legs":[{"steps":[
            {"maneuver":{"type":"depart","location":[${lng},${lat}]},"name":"Anderson Road","mode":"driving","distance":400.0,"duration":40.0,"intersections":[{}]},
            {"maneuver":{"type":"turn","modifier":"left","bearing_before":180,"bearing_after":180,"location":[${turn.lng},${turn.lat}]},"name":"Covell Boulevard","mode":"driving","distance":500.0,"duration":50.0,
             "intersections":[${ix(turn, firstLanes)},${ix(second, secondLanes)}]},
            {"maneuver":{"type":"arrive","location":[${poly.last().lng},${poly.last().lat}]},"name":"Covell Boulevard","mode":"driving","distance":0.0,"duration":0.0,"intersections":[{}]}]}]}"""
        return RouteGeometry.parseOsrmRoute(Json.parseToJsonElement(json).jsonObject)!!
    }

    private val allValid: String = lanes("left" to true, "left" to true, "straight/right" to true)
    private val split: String = lanes("left" to true, "left" to true, "straight/right" to false)

    @Test fun `the turn takes its lanes from the second carriageway`() {
        val m = route(allValid, 9.0, split).maneuvers[1]
        assertEquals(listOf(true, true, false), m.lanes.map { it.valid })
        val g = laneGuidance(m.lanes)!!
        assertEquals(LaneSide.LEFT to 2, g.side to g.count)
    }

    @Test fun `a junction on the road turned onto is past the turn and lends no lanes`() {
        assertNull(laneGuidance(route(allValid, 9.0, split, pastTurn = true).maneuvers[1].lanes))
        assertEquals(listOf(true, true, true), route(allValid, 9.0, split, pastTurn = true).maneuvers[1].lanes.map { it.valid })
    }

    @Test fun `a junction further on or a split at the turn itself is not borrowed`() {
        assertNull(laneGuidance(route(allValid, 60.0, split).maneuvers[1].lanes))
        val own = lanes("left" to true, "straight" to false, "straight/right" to false)
        assertEquals(listOf(true, false, false), route(own, 9.0, split).maneuvers[1].lanes.map { it.valid })
    }
}
