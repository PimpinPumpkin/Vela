package app.vela.core.data

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ElevationProfileTest {
    private val davis = LatLng(38.5449, -121.7405)
    private val sacramento = LatLng(38.5816, -121.4944)

    /** The longitude at whole-world pixel [px] on the z12 grid, so a test can put a point exactly where it needs one. */
    private fun lngAtPixel(px: Double) = px / (Terrarium.TILE_PX * 4096.0) * 360.0 - 180.0

    @Test fun decodesTerrariumColors() {
        assertEquals(0.0, Terrarium.decode(128, 0, 0), 1e-9)
        assertEquals(517.5, Terrarium.decode(130, 5, 128), 1e-9)
        assertEquals(-32768.0, Terrarium.decode(0, 0, 0), 1e-9)
    }

    @Test fun davisFallsInItsZ12Tile() {
        val tiles = Terrarium.tilesFor(listOf(davis))
        assertTrue(Terrarium.TileKey(12, 662, 1572) in tiles)
        val (px, py) = Terrarium.worldPixel(davis)
        assertEquals(662.8636, px / 256.0, 1e-3)
        assertEquals(1572.0475, py / 256.0, 1e-3)
    }

    @Test fun pointNearATileEdgeAlsoAsksForTheNeighbor() {
        val p = LatLng(davis.lat, lngAtPixel(662 * 256 + 255.7))
        val tiles = Terrarium.tilesFor(listOf(p))
        assertTrue(Terrarium.TileKey(12, 662, 1572) in tiles)
        assertTrue(Terrarium.TileKey(12, 663, 1572) in tiles)
    }

    @Test fun tileSetForADavisToSacramentoLineIsSmall() {
        val (pts, _) = Terrarium.sample(listOf(davis, sacramento))
        val tiles = Terrarium.tilesFor(pts)
        assertTrue(Terrarium.TileKey(12, 662, 1572) in tiles)
        assertTrue(Terrarium.TileKey(12, 665, 1571) in tiles)
        assertTrue("tiles=${tiles.size}", tiles.size in 4..10)
    }

    @Test fun shortLineIsSampledEvery40MetersWithBothEnds() {
        val b = LatLng(davis.lat + 1000.0 / 111_320.0, davis.lng)
        val (pts, ds) = Terrarium.sample(listOf(davis, b))
        assertEquals(davis, pts.first())
        assertEquals(b, pts.last())
        assertEquals(pts.size, ds.size)
        assertEquals(0.0, ds.first(), 1e-9)
        assertEquals(1000.0, ds.last(), 3.0)
        assertTrue("n=${pts.size}", pts.size in 25..28)
        for (i in 1 until ds.size) assertTrue(ds[i] > ds[i - 1])
    }

    @Test fun longLineIsCappedAt200Samples() {
        val (pts, ds) = Terrarium.sample(listOf(davis, sacramento))
        assertTrue("n=${pts.size}", pts.size in 199..201)
        assertTrue(ds.last() > 20_000.0)
    }

    @Test fun bilinearReadBlendsTheFourPixels() {
        // Height equals the whole-world pixel column, so a point at fractional pixel x reads x - 0.5.
        val p = LatLng(davis.lat, lngAtPixel(662 * 256 + 100.25))
        val h = Terrarium.heightAt(p) { gx, _ -> gx.toDouble() }
        assertEquals(662 * 256 + 99.75, h!!, 1e-3)
    }

    @Test fun missingPixelMeansNoHeight() {
        assertNull(Terrarium.heightAt(davis) { _, _ -> null })
        assertNull(Terrarium.profile(listOf(davis, sacramento)) { _, _ -> null })
    }

    @Test fun profileFollowsTheGround() {
        // A ramp that rises 1 m per z12 pixel going south (larger world y), the line runs south.
        val line = listOf(davis, LatLng(davis.lat - 0.02, davis.lng))
        val prof = Terrarium.profile(line) { _, gy -> gy.toDouble() }
        assertNotNull(prof)
        assertTrue(prof!!.meters.size >= 50)
        assertTrue(prof.meters.last() > prof.meters.first())
        assertEquals(prof.meters.first(), prof.minM, 1e-9)
        assertEquals(prof.meters.last(), prof.maxM, 1e-9)
    }

    @Test fun climbAndDescentIgnoreWobbleUnderThreeMeters() {
        val hills = ElevationProfile(doubleArrayOf(0.0, 1.0, 2.0, 3.0, 4.0, 5.0), doubleArrayOf(0.0, 10.0, 20.0, 10.0, 10.0, 0.0))
        assertEquals(0.0, hills.minM, 1e-9)
        assertEquals(20.0, hills.maxM, 1e-9)
        assertEquals(20.0, hills.climbM, 1e-9)
        assertEquals(20.0, hills.descentM, 1e-9)
        val wobble = ElevationProfile(doubleArrayOf(0.0, 1.0, 2.0, 3.0, 4.0), doubleArrayOf(5.0, 6.0, 7.0, 6.0, 5.0))
        assertEquals(0.0, wobble.climbM, 1e-9)
        assertEquals(0.0, wobble.descentM, 1e-9)
        val slow = ElevationProfile(DoubleArray(11) { it.toDouble() }, DoubleArray(11) { 100.0 + it })
        assertEquals(9.0, slow.climbM, 1e-9)
    }

    @Test fun labelsFollowTheUnitsSetting() {
        assertEquals("1,093 m", Terrarium.format(1093.4, imperial = false))
        assertEquals("3,587 ft", Terrarium.format(1093.4, imperial = true))
        assertEquals("-2 m", Terrarium.format(-1.8, imperial = false))
        assertEquals("↑102 m ↓87 m", Terrarium.climbLine(101.6, 87.4, imperial = false))
        assertEquals("↑333 ft ↓287 ft", Terrarium.climbLine(101.6, 87.4, imperial = true))  // 101.6 m = 333 ft, 87.4 m = 287 ft
        assertEquals(null, Terrarium.climbLine(0.2, 0.4, imperial = false))
        assertEquals(null, Terrarium.climbLine(0.0, 0.0, imperial = true))
    }

    @Test fun routeKeyChangesWithTheLine() {
        val a = Terrarium.routeKey(listOf(davis, sacramento))
        assertEquals(a, Terrarium.routeKey(listOf(davis, sacramento)))
        assertTrue(a != Terrarium.routeKey(listOf(davis, LatLng(38.58, -121.49))))
        assertEquals("", Terrarium.routeKey(emptyList()))
    }

    @Test fun routeKeySeesTheMiddleOfTheLine() {
        val a = LatLng(38.5449, -121.7405)
        val b = LatLng(38.55, -121.75)
        val flat = listOf(a, LatLng(38.547, -121.745), b)
        val ridge = listOf(a, LatLng(38.549, -121.741), b)
        assertTrue(Terrarium.routeKey(flat) != Terrarium.routeKey(ridge))
    }

    @Test fun tilesCoverEveryPixelHeightAtReads() {
        // 0.19 px into tile 663: heightAt reads pixel column 662*256+255, so tile 662 is needed too.
        val p = LatLng(davis.lat, lngAtPixel(663 * 256 + 0.19))
        val need = HashSet<Terrarium.TileKey>()
        Terrarium.heightAt(p) { gx, gy -> need += Terrarium.TileKey(12, gx / 256, gy / 256); 0.0 }
        assertTrue(Terrarium.tilesFor(listOf(p)).containsAll(need))
        assertTrue(Terrarium.TileKey(12, 662, 1572) in need)
    }

    @Test fun pixelsNearTheAntimeridianAndPolesStayInTheWorld() {
        val n = 256 * 4096
        for (p in listOf(LatLng(-0.0002, -179.9999), LatLng(0.01, -180.0), LatLng(0.0, 180.0), LatLng(85.2, 0.0), LatLng(-85.2, 10.0))) {
            val tiles = Terrarium.tilesFor(listOf(p))
            val h = Terrarium.heightAt(p) { gx, gy ->
                assertTrue("$p $gx,$gy", gx in 0 until n && gy in 0 until n)
                assertTrue(Terrarium.TileKey(12, gx / 256, gy / 256) in tiles)
                1.0
            }
            assertEquals(1.0, h!!, 1e-9)
        }
    }

    @Test fun cappedSampleNeverAddsATwinOfTheLastPoint() {
        val far = LatLng(davis.lat + 10_000.0 / 111_320.0, davis.lng)
        val (pts, ds) = Terrarium.sample(listOf(davis, far), cap = 200)
        assertTrue("n=${pts.size}", pts.size <= 200)
        assertEquals(pts.size, ds.size)
        assertTrue(ds[ds.size - 1] - ds[ds.size - 2] > 10.0)
    }

    @Test fun sampleAcrossTheAntimeridianTakesTheShortWay() {
        val (pts, _) = Terrarium.sample(listOf(LatLng(-16.8, 179.99), LatLng(-16.8, -179.99)))
        assertTrue(pts.all { kotlin.math.abs(it.lng) > 179.9 })
    }
}
