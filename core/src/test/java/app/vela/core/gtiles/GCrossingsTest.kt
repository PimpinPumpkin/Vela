package app.vela.core.gtiles

import app.vela.core.data.PaintedRoads
import app.vela.core.data.PaintedRoads.Kind
import app.vela.core.model.LatLng
import app.vela.core.model.bearingTo
import app.vela.core.model.distanceTo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sinh

/** Crosswalks read from the painted bars of a street tile, on tiles made here, and what the street paint does with them. */
class GCrossingsTest {
    private val key = GTileKey(17, 21211, 50303) // in Davis
    private val n = (1 shl 17).toDouble()
    private fun point(x: Double, y: Double) = LatLng(Math.toDegrees(atan(sinh(PI * (1 - 2 * y)))), x * 360 - 180)
    private val middle = point((key.x + 0.5) / n, (key.y + 0.5) / n)
    private val unitsPerM = 4096 / (40_075_016.7 * cos(Math.toRadians(middle.lat)) / n)
    private fun at(east: Double, north: Double) = LatLng(middle.lat + north / 110_996.0, middle.lng + east / (111_320.0 * cos(Math.toRadians(middle.lat))))

    /** [count] bars of 4 m by 0.9 m, 1.5 m apart, the walk through ([east], [north]) m from the tile's middle, [deg] off east. */
    private fun TileWriter.walk(east: Double, north: Double, count: Int = 8, deg: Double = 0.0) = apply {
        val a = Math.toRadians(deg)
        for (i in 0 until count) {
            val along = (i - (count - 1) / 2.0) * 1.5
            val ring = listOf(-0.45 to -2.0, 0.45 to -2.0, 0.45 to 2.0, -0.45 to 2.0).flatMap { (u, v) ->
                val e = east + (along + u) * cos(a) - v * sin(a); val no = north + (along + u) * sin(a) + v * cos(a)
                listOf((2048 + e * unitsPerM).toInt(), (2048 - no * unitsPerM).toInt())
            }
            area(0, 581, 3508, 3579, rings = listOf(ring.toIntArray()))
        }
    }
    private fun tile() = TileWriter(key.z, key.x, key.y, extent = 4096)
    private fun walks(t: TileWriter) = GCrossings.walks(mapOf(key to GCrossings.bars(t.payload())!!))

    @Test fun `bars in a row are one walk from end to end`() {
        val got = walks(tile().area(0, 581, 3508, rings = listOf(TileWriter.box(0, 0, 4096, 4096))).walk(0.0, 0.0).walk(40.0, 30.0, deg = 90.0))
        assertEquals(2, got.size)
        val w = got.minByOrNull { it[0].distanceTo(middle) }!!
        assertEquals(8 * 1.5, w[0].distanceTo(w[1]), 0.6)
        assertEquals(0.0, LatLng((w[0].lat + w[1].lat) / 2, (w[0].lng + w[1].lng) / 2).distanceTo(middle), 0.5)
    }

    @Test fun `two bars are no walk, and one cut off at a missing tile is left out`() {
        assertTrue(walks(tile().walk(0.0, 0.0, count = 2)).isEmpty())
        val edge = 2048 / unitsPerM
        assertTrue(walks(tile().walk(edge - 6.0, 0.0)).isEmpty()) // its end lies on the next tile's border
    }

    /** A street going north through the middle, with a crossing street far enough away. */
    private val street = PaintedRoads.Way(mapOf("highway" to "residential", "name" to "F St", "lanes" to "2"), listOf(at(0.0, -100.0), at(0.0, 100.0)))
    private fun crosswalks(ways: List<PaintedRoads.Way>, t: TileWriter, drive: Boolean = false) =
        PaintedRoads.build(ways, mainlineArrows = drive, country = "US", mapRoads = !drive, walks = walks(t)).filter { it.kind == Kind.CROSSWALK }

    @Test fun `a walk is drawn where the map data has none, square to our road and as wide`() {
        for (drive in listOf(false, true)) {
            val got = crosswalks(listOf(street), tile().walk(0.0, 20.0, deg = 5.0), drive)
            val c = got.single()
            assertEquals("tile", c.source)
            assertEquals(90.0, c.points[0].bearingTo(c.points[1]).let { minOf(it, 360 - it) }, 1.0)
            assertTrue(c.points[0].distanceTo(c.points[1]) in 10.5..12.5)
        }
    }

    @Test fun `a mapped crossing wins and does not move`() {
        val mapped = PaintedRoads.Way(mapOf("highway" to "footway", "footway" to "crossing"), listOf(at(-6.0, 20.0), at(6.0, 20.0)))
        val alone = crosswalks(listOf(street, mapped), tile())
        assertEquals(alone, crosswalks(listOf(street, mapped), tile().walk(0.0, 26.0)))
        val far = crosswalks(listOf(street, mapped), tile().walk(0.0, 60.0))
        assertEquals(2, far.size)
        assertTrue(far.containsAll(alone))
    }

    @Test fun `one that belongs to no road of ours is left out`() {
        assertTrue(crosswalks(listOf(street), tile().walk(0.0, 20.0, deg = 30.0)).isEmpty())
        assertTrue(crosswalks(listOf(street), tile().walk(60.0, 20.0)).isEmpty())
    }
}
