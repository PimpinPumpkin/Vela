package app.vela.core.data

import app.vela.core.config.Calibration
import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.source.LiveSources
import app.vela.core.source.SourceAnswer
import app.vela.core.source.SourceHealth
import app.vela.core.source.charger
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.Instant

/** OpenStreetMap charging station socket parsing and ChargePoint fallback tests. */
class OsmChargersTest {
    @get:Rule val tmp = TemporaryFolder()
    private val davis = LatLng(38.54255, -121.72583)

    @Before fun reset() {
        SourceHealth.reset()
        OsmChargers.clear()
    }

    @Test fun `parses socket types, power ratings and counts while dropping restricted and e-bike stations`() {
        val supercharger = OsmChargers.parseSockets(
            mapOf(
                "amenity" to "charging_station",
                "access" to "customers",
                "socket:nacs" to "16",
                "socket:nacs:output" to "250",
            ),
        )
        assertEquals(1, supercharger.size)
        assertEquals("NACS", supercharger[0].plug)
        assertEquals(250.0, supercharger[0].kw, 0.01)
        assertEquals(16, supercharger[0].known)

        val multi = OsmChargers.parseSockets(
            mapOf(
                "socket:type2_combo" to "4",
                "socket:type2_combo:output" to "50 kW; 150 kW",
                "socket:chademo" to "2",
                "socket:chademo:output" to "50kW",
                "socket:type2" to "yes",
                "socket:type2:output" to "22000 W",
                "socket:schuko" to "no",
            ),
        )
        assertEquals(listOf("CCS2", "CHAdeMO", "Type 2"), multi.map { it.plug })
        assertEquals(listOf(150.0, 50.0, 22.0), multi.map { it.kw })
        assertEquals(listOf(4, 2, 0), multi.map { it.known })

        // Single socket=yes falls back to station capacity.
        val singleYes = OsmChargers.parseSockets(
            mapOf("socket:type1_combo" to "yes", "socket:type1_combo:output" to "350 kW", "capacity" to "6"),
        )
        assertEquals(6, singleYes.single().known)
        assertEquals("CCS1", singleYes.single().plug)

        assertTrue(OsmChargers.parseSockets(mapOf("access" to "private", "socket:type2" to "2")).isEmpty())
        assertTrue(OsmChargers.parseSockets(mapOf("motorcar" to "no", "bicycle" to "yes", "socket:schuko" to "4")).isEmpty())
    }

    @Test fun `matches station by brand or address and merges sibling posts`() {
        val post1 = OsmChargers.parseStation(
            davis,
            mapOf(
                "brand" to "Tesla Supercharger",
                "addr:housenumber" to "2151",
                "addr:street" to "Cowell Boulevard",
                "socket:nacs" to "8",
                "socket:nacs:output" to "250",
            ),
        )!!
        val post2 = OsmChargers.parseStation(
            LatLng(davis.lat + 0.0001, davis.lng),
            mapOf(
                "brand" to "Tesla Supercharger",
                "addr:housenumber" to "2151",
                "addr:street" to "Cowell Boulevard",
                "socket:nacs" to "8",
                "socket:nacs:output" to "250",
            ),
        )!!
        val other = OsmChargers.parseStation(
            LatLng(davis.lat + 0.0002, davis.lng),
            mapOf("brand" to "EVgo", "socket:type1_combo" to "2", "socket:type1_combo:output" to "100 kW"),
        )!!

        val place = Place("p", "Tesla Supercharger", davis, category = "Electric vehicle charging station", address = "2151 Cowell Blvd, Davis, CA 95618")
        val got = checkNotNull(OsmChargers.match(listOf(other, post1, post2), place))
        assertEquals("OpenStreetMap", got.label)
        assertFalse(got.live)
        assertEquals(1, got.plugs.size)
        assertEquals("NACS", got.plugs[0].plug)
        assertEquals(250.0, got.plugs[0].kw, 0.01)
        assertEquals(16, got.plugs[0].known)

        // Too far away gives nothing.
        val farPlace = Place("p2", "Other Charger", LatLng(davis.lat + 0.01, davis.lng), category = "Charging station")
        assertNull(OsmChargers.match(listOf(post1), farPlace))
    }

    @Test fun `amperes are not kilowatts and Tesla's own plug is not called NACS`() {
        assertEquals(0.0, OsmChargers.parsePowerKw("32 A"), 0.0)
        assertEquals(0.0, OsmChargers.parsePowerKw("400 V"), 0.0)
        assertEquals(22.0, OsmChargers.parsePowerKw("11 - 22 kW"), 0.0)
        assertEquals(22.0, OsmChargers.parsePowerKw("22 kVA"), 0.0)
        assertEquals(50.0, OsmChargers.parsePowerKw("50"), 0.0)
        assertEquals("Tesla", OsmChargers.parseSockets(mapOf("socket:tesla_supercharger" to "8")).single().plug)
    }

    @Test fun `a station without plug tags does not borrow a neighbor's plugs`() {
        val own = OsmChargers.parseStation(davis, mapOf("brand" to "Tesla Supercharger"))!!
        val other = OsmChargers.parseStation(
            LatLng(davis.lat + 0.0002, davis.lng),
            mapOf("brand" to "EVgo", "socket:type1_combo" to "2"),
        )!!
        val place = Place("p", "Tesla Supercharger", davis, category = "Electric vehicle charging station")
        assertNull(OsmChargers.match(listOf(own, other), place))
        assertNull(OsmChargers.parseStation(davis, mapOf("access" to "private", "socket:type2" to "2")))
    }

    @Test fun `LiveSources falls back to OSM when ChargePoint has no station or is outside its region`() = runBlocking {
        val now = Instant.parse("2026-12-22T23:35:00Z").toEpochMilli()
        val station = checkNotNull(
            OsmChargers.parseStation(
                LatLng(35.6812, 139.7671),
                mapOf("brand" to "Enechange", "socket:chademo" to "2", "socket:chademo:output" to "90 kW"),
            ),
        )
        var osmCalls = 0
        val live = LiveSources(
            http = { _, _ -> SourceAnswer.Page(200, "", "{\"station_list\":{\"stations\":[]}}") },
            dir = tmp.newFolder(),
            now = { now },
            calibration = { Calibration.DEFAULT },
            osmChargers = { place ->
                osmCalls++
                OsmChargers.match(listOf(station), place)
            },
        )
        // Tokyo: outside ChargePoint boxes, served by OSM fallback.
        val tokyo = Place("jp", "Enechange Charging Station", LatLng(35.6812, 139.7671), category = "Electric vehicle charging station")
        val got = checkNotNull(live.charger(tokyo) { true })
        assertEquals("OpenStreetMap", got.label)
        assertFalse(got.live)
        assertEquals("CHAdeMO", got.plugs.single().plug)
        assertEquals(90.0, got.plugs.single().kw, 0.01)
        assertEquals(2, got.plugs.single().known)
        assertEquals(1, osmCalls)

        // Non-charging place never queries Overpass.
        val cafe = Place("c", "Cafe", LatLng(35.6812, 139.7671), category = "Coffee shop")
        assertNull(live.charger(cafe) { true })
        assertEquals(1, osmCalls)
    }

    @Test fun `query filters restricted access and stays on one line`() {
        val q = OsmChargers.query(davis)
        assertTrue(q.contains("amenity\"=\"charging_station"))
        assertTrue(q.contains("(around:75,38.54255,-121.72583)"))
        assertFalse(q.contains("\n"))
    }
}
