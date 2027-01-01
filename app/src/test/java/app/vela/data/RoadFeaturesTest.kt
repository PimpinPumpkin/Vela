package app.vela.data

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.Random
import java.util.zip.GZIPOutputStream

class RoadFeaturesTest {
    private fun gzip(text: String) = ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { it.write(text.toByteArray()) } }.toByteArray().inputStream()

    private fun around(south: Double, west: Double, high: Double, wide: Double, count: Int, seed: Long): RoadFeatures.Loaded {
        val r = Random(seed)
        return RoadFeatures.Loaded(
            DoubleArray(count) { south + r.nextDouble() * high },
            DoubleArray(count) { west + r.nextDouble() * wide },
            ByteArray(count) { "STRHC"[r.nextInt(5)].code.toByte() },
            ShortArray(count) { (r.nextInt(181) - 1).toShort() },
        )
    }

    /** The index finds what a walk over every feature finds, for boxes inside, across and beside the region. */
    private fun check(l: RoadFeatures.Loaded, south: Double, west: Double, high: Double, wide: Double) {
        val r = Random(7)
        repeat(300) {
            val s = south - high * 0.2 + r.nextDouble() * high * 1.4; val w = west - wide * 0.2 + r.nextDouble() * wide * 1.4
            val n = s + r.nextDouble() * high * 0.3; val e = w + r.nextDouble() * wide * 0.3
            val found = ArrayList<Int>().also { f -> l.inBox(s, w, n, e) { i -> f.add(i) } }
            val all = l.lat.indices.filter { l.lat[it] in s..n && l.lng[it] in w..e }
            assertEquals(all, found.sorted())
        }
    }

    @Test fun `a box finds the features inside it`() = check(around(38.3, -122.0, 0.6, 0.8, 4_000, 1), 38.3, -122.0, 0.6, 0.8)

    @Test fun `a region around the equator and the zero meridian`() = check(around(-1.5, -2.5, 3.0, 5.0, 4_000, 2), -1.5, -2.5, 3.0, 5.0)

    @Test fun `a region as wide as the world`() = check(around(41.0, -180.0, 40.0, 360.0, 4_000, 3), 41.0, -180.0, 40.0, 360.0)

    @Test fun `an empty region and one with a single feature`() {
        val none = RoadFeatures.parse(gzip(""))
        none.inBox(-90.0, -180.0, 90.0, 180.0) { error("nothing to find") }
        val one = RoadFeatures.parse(gzip("38.544907\t-121.740517\tS\t90\n"))
        val found = ArrayList<Int>().also { f -> one.inBox(38.5, -121.8, 38.6, -121.7) { f.add(it) } }
        assertEquals(listOf(0), found)
    }

    @Test fun `lines are read with and without a bearing and a broken one is left out`() {
        val l = RoadFeatures.parse(gzip("38.5\t-121.7\tS\t45\n-0.25\t0.5\tT\nbroken\n38.6\t-121.6\tC\t\n"))
        assertEquals(listOf(38.5, -0.25, 38.6), l.lat.toList())
        assertEquals(listOf(-121.7, 0.5, -121.6), l.lng.toList())
        assertEquals("STC", String(l.kind))
        assertEquals(listOf(45, -1, -1), l.bearing.map { it.toInt() })
    }

    @Test fun theNewestGoesLastAndTheOldestLeaves() {
        val held = mapOf("a" to 1, "b" to 2, "c" to 3)
        assertEquals(listOf("b", "c", "a"), held.withNewest("a", 1, 3).keys.toList())
        assertEquals(mapOf("b" to 2, "c" to 3, "d" to 4), held.withNewest("d", 4, 3))
    }

    @Test fun aReadUnderWayKeepsItsRegions() {
        val held = mapOf("a" to 1)
        val reading = held.values.iterator()
        held.withNewest("a", 2, 1)
        assertEquals(1, reading.next())
    }
}
