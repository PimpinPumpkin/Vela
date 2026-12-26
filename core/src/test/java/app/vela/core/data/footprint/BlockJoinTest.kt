package app.vela.core.data.footprint

import app.vela.core.data.footprint.TileFixtures.building
import app.vela.core.data.footprint.TileFixtures.rect
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Joining the pieces of one building cut at a tile edge must never chain in other buildings: in a dense
 * block many buildings have the same area inside the seam strip, so equal area alone is not "the same feature".
 * Real tiles: two trimmed (building layer only) z14 OpenFreeMap tiles of downtown San Francisco, side by side.
 */
class BlockJoinTest {
    private fun ll(tx: Int, ty: Int, px: Int, py: Int) = PlaceFootprint.toLatLng(Pt(tx * 4096.0 + px, ty * 4096.0 + py))

    private fun resolve(tiles: Map<Pair<Int, Int>, ByteArray>, category: String, at: app.vela.core.model.LatLng, key: String): FootprintOutcome {
        val src = FootprintSources(tile = { _, x, y -> tiles[x to y] }, nominatim = { _, _ -> null }, overpass = { _, _ -> null })
        return runBlocking { PlaceFootprint(src).resolve(key, "Place", category, at) }
    }

    @Test fun aBuildingCutAtTheEdgeJoinsItsOwnCopyButNotAnotherBuildingOfTheSameSize() {
        val a = TileFixtures.encode(building(emptyMap(), rect(3900, 1000, 4160, 1100)))
        // Tile B: the same building cut the other way, and a different building with the same area in the strip.
        val b = TileFixtures.encode(building(emptyMap(), rect(-64, 1000, 64, 1100)), building(emptyMap(), rect(-64, 2000, 64, 2100)))
        val out = resolve(mapOf((2651 to 6288) to a, (2652 to 6288) to b), "Library", ll(2651, 6288, 4000, 1050), "cut")
        assertNotNull(out.reason, out.footprint)
        assertEquals(out.reason, 2, out.footprint!!.fills.size)
        val mpu = PlaceFootprint.metersPerUnit(ll(2651, 6288, 4000, 1050).lat)
        assertEquals(out.reason, 260.0 * 100.0 * mpu * mpu, out.footprint!!.m2, 0.05 * 260.0 * 100.0 * mpu * mpu)
    }

    @Test fun aDenseDowntownBlockStaysOneBuildingAndFast() {
        val tiles = mapOf(
            (2620 to 6332) to TileFixtures.res("sf_14_2620_6332.pbf"),
            (2621 to 6332) to TileFixtures.res("sf_14_2621_6332.pbf"),
        )
        val polys = PlaceFootprint.decodePolygons(tiles.getValue(2620 to 6332), 14, 2620, 6332)
        val mpu = PlaceFootprint.metersPerUnit(37.7855)
        val seeds = polys.filter { it.maxX >= 2620 * 4096.0 + 3700 && (it.minX + it.maxX) / 2 < 2621 * 4096.0 && it.minY >= 6332 * 4096.0 && it.area() * mpu * mpu in 80.0..6000.0 }
        assertTrue(seeds.size > 100)
        var worst = 0L
        var checked = 0
        for ((i, s) in seeds.withIndex()) {
            if (i % 4 != 0) continue
            val pin = Pt((s.minX + s.maxX) / 2, (s.minY + s.maxY) / 2)
            val own = PlaceFootprint.pickBuilding(polys, PlaceFootprint.toWorld(PlaceFootprint.toLatLng(pin)), mpu) ?: continue
            val t0 = System.nanoTime()
            val out = resolve(tiles, "Library", PlaceFootprint.toLatLng(pin), "k$i")
            val ms = (System.nanoTime() - t0) / 1_000_000
            worst = maxOf(worst, ms)
            val fp = out.footprint ?: continue
            checked++
            assertTrue("${out.reason} own=${own.area() * mpu * mpu}", fp.fills.size <= 4)
            assertTrue("${out.reason} own=${own.area() * mpu * mpu} holes=${own.holes.size} outerM2=${kotlin.math.abs(PlaceFootprint.signedArea(own.outer)) * mpu * mpu} hide=${own.hide3d} bbox=${own.minX - own.tx * 4096.0},${own.maxX - own.tx * 4096.0},${own.minY - own.ty * 4096.0},${own.maxY - own.ty * 4096.0} polys=${polys.count { it.contains(pin) }}", fp.m2 <= 4.0 * own.area() * mpu * mpu)
            assertTrue(out.reason, !out.reason.contains("capped"))
        }
        println("BLOCKJOIN checked=$checked worstMs=$worst")
        assertTrue(checked > 20)
        assertTrue("worst $worst ms", worst < 1000)
    }
}
