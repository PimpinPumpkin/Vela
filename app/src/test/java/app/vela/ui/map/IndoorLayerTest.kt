package app.vela.ui.map

import app.vela.core.indoor.Connector
import app.vela.core.indoor.ConnectorKind
import app.vela.core.indoor.Corridor
import app.vela.core.indoor.Entrance
import app.vela.core.indoor.EntranceKind
import app.vela.core.indoor.IndoorFetch
import app.vela.core.indoor.IndoorLevel
import app.vela.core.indoor.IndoorPoi
import app.vela.core.indoor.IndoorRepository
import app.vela.core.indoor.IndoorVenue
import app.vela.core.indoor.Room
import app.vela.core.indoor.RoomKind
import app.vela.core.model.LatLng
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The pure parts of the indoor map UI: when it shows, the floor order, the GeoJSON per floor, the tapped place. */
class IndoorLayerTest {
    // A box near the Davis fixture: 0.002 deg square.
    private val ring = listOf(LatLng(38.5400, -121.7500), LatLng(38.5400, -121.7480), LatLng(38.5420, -121.7480), LatLng(38.5420, -121.7500))
    private val room = listOf(LatLng(38.5405, -121.7495), LatLng(38.5405, -121.7490), LatLng(38.5410, -121.7490), LatLng(38.5410, -121.7495))

    private fun venue(refs: List<String> = listOf("0", "1", "-1"), default: String? = "0") = IndoorVenue(
        id = "w1", name = "Mall", outline = ring,
        levels = refs.map { r ->
            IndoorLevel(
                ref = r, displayName = r,
                rooms = if (r == "-1") emptyList() else listOf(Room(room, "Shoe Shop", RoomKind.TENANT), Room(room, null, RoomKind.SERVICE)),
                corridors = if (r == "-1") emptyList() else listOf(Corridor(room, true), Corridor(listOf(room[0], room[2]), false)),
                pois = if (r == "-1") emptyList() else listOf(IndoorPoi(LatLng(38.5407, -121.7492), "Shoe \"Shop\"", "shop", r, "n$r")),
                connectors = if (r == "0") listOf(Connector(LatLng(38.5408, -121.7492), ConnectorKind.ESCALATOR)) else emptyList(),
            )
        },
        entrances = listOf(Entrance(LatLng(38.5400, -121.7490), EntranceKind.MAIN, 180.0)),
        defaultLevelRef = default,
    )

    private fun propsOf(json: String): List<JSONObject> {
        val feats = JSONObject(json).getJSONArray("features")
        return (0 until feats.length()).map { feats.getJSONObject(it).getJSONObject("properties") }
    }

    @Test fun `indoor shows from MIN_ZOOM over the venue and not below`() {
        val v = venue()
        val over = LatLng(38.5410, -121.7490)
        assertTrue(IndoorLayer.visible(IndoorLayer.MIN_ZOOM, v, over))
        assertFalse(IndoorLayer.visible(IndoorLayer.MIN_ZOOM - 0.1, v, over))
        assertFalse(IndoorLayer.visible(18.0, v, LatLng(38.60, -121.70)))
        assertFalse(IndoorLayer.visible(18.0, null, over))
    }

    @Test fun `a footprint only or geometry-less venue draws nothing and has no selector`() {
        val v = venue(refs = emptyList(), default = null)
        assertFalse(IndoorLayer.visible(18.0, v, LatLng(38.5410, -121.7490)))
        assertFalse(IndoorUi(v, null, shown = true).drawable)
        assertFalse(IndoorUi(venue(listOf("0")), "0", shown = true).selectorVisible)
        assertTrue(IndoorUi(venue(), "0", shown = true).selectorVisible)
        assertFalse(IndoorUi(venue(), "0", shown = false).selectorVisible)
        val poiOnly = IndoorVenue(
            id = "w2", name = "Poi Only", outline = ring,
            levels = listOf("0", "-1").map { r -> IndoorLevel(ref = r, displayName = r) },
            entrances = emptyList(),
        )
        assertFalse(IndoorLayer.visible(18.0, poiOnly, LatLng(38.5410, -121.7490)))
        assertFalse(IndoorUi(poiOnly, "0", shown = true).drawable)
        assertFalse(IndoorUi(poiOnly, "0", shown = true).selectorVisible)
    }

    @Test fun `floors list high to low and the default floor is the entrance level`() {
        val v = venue()
        assertEquals(listOf("1", "0", "-1"), IndoorUi(v, "0", true).floors.map { it.ref })
        assertEquals("0", IndoorUi.defaultLevel(v))
        assertEquals("0", IndoorUi.defaultLevel(venue(default = null)))
        assertEquals("-1", IndoorUi.defaultLevel(venue(listOf("1", "-1"), null)))
    }

    @Test fun `geojson is valid and holds one slab per floor with the right color`() {
        val props = propsOf(IndoorLayer.geoJson(venue(), dark = true))
        assertEquals(1, props.count { it.getString("kind") == "outline" })
        val slabs = props.filter { it.getString("kind") == "slab" }.associate { it.getString("level") to it.getString("c") }
        assertEquals(setOf("0", "1", "-1"), slabs.keys)
        assertEquals("#2f374c", slabs["0"])
        assertEquals("#2b3b65", slabs["-1"]) // a floor with no rooms is one bare slab
        val roomFills = props.filter { it.getString("kind") == "room" }.groupBy { it.getString("level") }
        assertTrue(roomFills.getValue("0").any { it.getString("c") == "#404968" })
        assertTrue(roomFills.getValue("1").any { it.getString("c") == "#3d4663" })
        assertFalse(roomFills.containsKey("-1"))
    }

    @Test fun `tenants entrances and connectors carry their floor and the quote is escaped`() {
        val props = propsOf(IndoorLayer.geoJson(venue(), dark = true))
        val pois = props.filter { it.getString("kind") == "poi" }
        assertEquals(setOf("0", "1"), pois.map { it.getString("level") }.toSet())
        assertEquals("Shoe \"Shop\"", pois.first().getString("name"))
        assertEquals("vela-poi-shop", pois.first().getString("icon"))
        assertEquals("#68b0f0", pois.first().getString("ink"))
        val ent = props.single { it.getString("kind") == "ent" }
        assertEquals("0", ent.getString("level")) // no level tag: the default floor
        assertEquals(180.0, ent.getDouble("bearing"), 0.0)
        assertEquals("vela-indoor-escalator", props.single { it.getString("kind") == "conn" }.getString("icon"))
    }

    @Test fun `a missing group image falls back to the default pin`() {
        val json = IndoorLayer.geoJson(venue(), dark = false) { it != "shop" }
        assertTrue(json.contains("vela-poi-default"))
    }

    @Test fun `food is orange and shops blue`() {
        assertEquals("#f0b177", IndoorLayer.inkFor("food", true))
        assertEquals("#f0b177", IndoorLayer.inkFor("cafe", true))
        assertEquals("#68b0f0", IndoorLayer.inkFor("shop", true))
    }

    @Test fun `a tapped tenant opens as a place with its level line`() {
        val p = IndoorLayer.placeOf("Corner Cafe", "cafe", 38.54, -121.75, "1", "node/5")
        assertEquals("indoor:node/5", p.id)
        assertEquals("Cafe", p.category)
        assertEquals("Level 1", p.address)
        assertEquals(38.54, p.location.lat, 0.0)
    }

    @Test fun `mix blends hex color`() {
        assertEquals("#808080", IndoorLayer.mix("#000000", "#ffffff", 0.5))
        assertEquals("#404968", IndoorLayer.mix("#404968", "#2f374c", 0.0))
    }

    @Test fun `controller probes once, picks the default floor, remembers a chosen one`() {
        val v = venue()
        var calls = 0
        val dir = java.nio.file.Files.createTempDirectory("indoor-ui").toFile()
        val repo = IndoorRepository(dir, { _, _, _ -> calls++; IndoorFetch.Done(v) }, isOnline = { true }, lowData = { false }, minGapMs = 0)
        val c = IndoorController(repo, CoroutineScope(Job() + Dispatchers.Unconfined))
        assertNull(c.state.value.venue)
        c.probe(38.5410, -121.7490, nowMs = 1_000L)
        waitFor { c.state.value.venue != null }
        assertEquals("0", c.state.value.level)
        c.selectLevel("1")
        assertEquals("1", c.state.value.level)
        c.selectLevel("nope")
        assertEquals("1", c.state.value.level)
        // The venue held covers the point: no second request.
        c.probe(38.5412, -121.7491, nowMs = 100_000L)
        Thread.sleep(100)
        assertEquals(1, calls)
        c.setShown(true)
        assertTrue(c.state.value.drawable)
        dir.deleteRecursively()
    }

    private fun waitFor(cond: () -> Boolean) {
        val end = System.currentTimeMillis() + 5_000
        while (!cond() && System.currentTimeMillis() < end) Thread.sleep(20)
        assertTrue("timed out", cond())
    }
}
