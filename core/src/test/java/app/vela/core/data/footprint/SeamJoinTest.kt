package app.vela.core.data.footprint

import app.vela.core.data.footprint.TileFixtures.building
import app.vela.core.data.footprint.TileFixtures.rect
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A building cut at a tile line is drawn whole or not at all: never the half from one tile (Davis tile numbers, made-up walls). */
class SeamJoinTest {

    private fun ll(px: Int, py: Int) = PlaceFootprint.toLatLng(Pt(2651 * 4096.0 + px, 6288 * 4096.0 + py))
    private val west = TileFixtures.encode(building(emptyMap(), rect(3800, 1000, 4160, 1600)))
    private val eastSplit = TileFixtures.encode(
        building(emptyMap(), rect(-64, 1000, 300, 1500)),
        building(emptyMap(), rect(-64, 1500, 300, 1600)),
    )

    private fun resolver(tiles: Map<Pair<Int, Int>, ByteArray>) =
        PlaceFootprint(FootprintSources(tile = { _, x, y -> tiles[x to y] }, nominatim = { _, _ -> null }, overpass = { _, _ -> null }))

    @Test fun theOtherHalfIsFoundWhenItsTileHoldsItInTwoPolygons() = runBlocking {
        val pin = ll(3900, 1200)
        val out = resolver(mapOf((2651 to 6288) to west, (2652 to 6288) to eastSplit)).resolve("m", "Arena", "Arena", pin)
        assertNotNull(out.reason, out.footprint)
        assertEquals(out.reason, 3, out.footprint!!.fills.size)
        val mpu = PlaceFootprint.metersPerUnit(pin.lat)
        val whole = (4096.0 - 3800 + 300) * 600 * mpu * mpu
        assertEquals(out.reason, whole, out.footprint!!.m2, whole * 0.01)
    }

    @Test fun nothingIsDrawnUntilTheNeighborTileLoads() = runBlocking {
        val tiles = HashMap<Pair<Int, Int>, ByteArray>()
        tiles[2651 to 6288] = west
        val r = resolver(tiles)
        val first = r.resolve("m", "Arena", "Arena", ll(3900, 1200))
        assertNull(first.reason, first.footprint)
        assertTrue(first.reason, PlaceFootprint.tileMissing(first.reason))
        tiles[2652 to 6288] = eastSplit
        // Not remembered as a failure: the same key asks again and draws the whole building.
        val second = r.resolve("m", "Arena", "Arena", ll(3900, 1200))
        assertEquals(second.reason, 3, second.footprint!!.fills.size)
    }
}
