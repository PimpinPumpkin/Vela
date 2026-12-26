package app.vela.core.tiles

import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Place names of the zoom below, merged into one tile. */
class PlaceTileMergeTest {
    private class P(val x: Int, val y: Int, val cls: String, val name: String, val rank: Int)

    private fun zze(v: Int) = (v shl 1) xor (v shr 31)
    private fun str(field: Int, s: String, o: PlaceTileMerge.Out) { val b = s.toByteArray(); o.varint(((field shl 3) or 2).toLong()); o.varint(b.size.toLong()); o.raw(b, 0, b.size) }

    /** One tile with a `place` layer of the given points, plus a `road` layer that must never survive a merge. */
    private fun tile(points: List<P>, gz: Boolean = false): ByteArray {
        val keys = listOf("class", "name", "rank")
        val vals = ArrayList<PlaceTileMerge.Out>()
        fun value(s: String): Int { val v = PlaceTileMerge.Out(); str(1, s, v); vals += v; return vals.size - 1 }
        val l = PlaceTileMerge.Out()
        l.varint((15 shl 3).toLong()); l.varint(2)
        str(1, "place", l)
        points.forEachIndexed { i, p ->
            val f = PlaceTileMerge.Out()
            f.varint((1 shl 3).toLong()); f.varint(i.toLong() + 1)
            val t = PlaceTileMerge.Out()
            t.varint(0); t.varint(value(p.cls).toLong()); t.varint(1); t.varint(value(p.name).toLong()); t.varint(2); t.varint(value(p.rank.toString()).toLong())
            f.field(2, t)
            f.varint((3 shl 3).toLong()); f.varint(1)
            val g = PlaceTileMerge.Out(); g.varint(1L or (1L shl 3)); g.varint(zze(p.x).toLong()); g.varint(zze(p.y).toLong()); f.field(4, g)
            l.field(2, f)
        }
        for (k in keys) str(3, k, l)
        for (v in vals) l.field(4, v)
        l.varint((5 shl 3).toLong()); l.varint(4096)
        val road = PlaceTileMerge.Out()
        road.varint((15 shl 3).toLong()); road.varint(2); str(1, "transportation", road)
        val rf = PlaceTileMerge.Out(); rf.varint((3 shl 3).toLong()); rf.varint(2)
        val rg = PlaceTileMerge.Out(); listOf(1 or (1 shl 3), zze(10), zze(10), 2 or (1 shl 3), zze(20), zze(20)).forEach { rg.varint(it.toLong()) }; rf.field(4, rg)
        road.field(2, rf); str(3, "class", road); road.varint((5 shl 3).toLong()); road.varint(4096)
        val t = PlaceTileMerge.Out(); t.field(3, l); t.field(3, road)
        val raw = t.bytes()
        if (!gz) return raw
        val bo = ByteArrayOutputStream(); GZIPOutputStream(bo).use { it.write(raw) }; return bo.toByteArray()
    }

    private class Got(val x: Int, val y: Int, val cls: String, val name: String, val rank: String)

    private fun read(bytes: ByteArray): List<Got> {
        val layers = PlaceTileMerge.parse(bytes)
        assertEquals(1, layers.size) // only the place layer remains
        val l = layers[0]
        fun s(off: Int, end: Int, isValue: Boolean): String {
            var p = off + 1
            var len = 0; var sh = 0
            while (true) { val c = l.src[p++].toInt() and 0xff; len = len or ((c and 0x7f) shl sh); if (c < 0x80) break; sh += 7 }
            if (!isValue) return String(l.src, p, len)
            p++ // inner tag
            var n = 0; sh = 0
            while (true) { val c = l.src[p++].toInt() and 0xff; n = n or ((c and 0x7f) shl sh); if (c < 0x80) break; sh += 7 }
            return String(l.src, p, n)
        }
        val keys = l.keyOff.indices.map { s(l.keyOff[it], l.keyEnd[it], false) }
        val vals = l.valOff.indices.map { s(l.valOff[it], l.valEnd[it], true) }
        return l.feats.map { f ->
            val m = HashMap<String, String>()
            var k = 0; while (k + 1 < f.tags.size) { m[keys[f.tags[k]]] = vals[f.tags[k + 1]]; k += 2 }
            Got(f.xy[0], f.xy[1], m["class"]!!, m["name"]!!, m["rank"]!!)
        }
    }

    @Test fun fourChildrenBecomeOneTileWithRescaledCoordinates() {
        val kids = arrayOf<ByteArray?>(
            tile(listOf(P(1000, 2000, "quarter", "NW Hood", 3), P(500, 500, "suburb", "Dropped Suburb", 1), P(5, 5, "neighbourhood", "Corner", 9))),
            tile(listOf(P(4000, 100, "neighbourhood", "NE Hood", 4)), gz = true),
            tile(emptyList()), // an empty child is fine
            tile(listOf(P(0, 4000, "quarter", "SE Hood", 5))),
        )
        val out = PlaceTileMerge.mergeUp(kids, "place", "class", setOf("quarter", "neighbourhood"))
        assertNotNull(out)
        val got = read(out!!).associateBy { it.name }
        assertEquals(setOf("NW Hood", "Corner", "NE Hood", "SE Hood"), got.keys) // suburb and the road layer are gone
        assertEquals(500 to 1000, got["NW Hood"]!!.x to got["NW Hood"]!!.y) // child (0,0): half of the child coordinate
        assertEquals((4000 + 4096) / 2 to 50, got["NE Hood"]!!.x to got["NE Hood"]!!.y) // child (1,0): shifted right by half an extent
        assertEquals(2048 to (4000 + 4096) / 2, got["SE Hood"]!!.x to got["SE Hood"]!!.y) // index 3 is child (1,1): both axes shifted
    }

    @Test fun namesAndRankSurvive() {
        val out = PlaceTileMerge.mergeUp(arrayOf(tile(listOf(P(10, 10, "quarter", "Nom d'un Quartier", 7))), null, null, null), "place", "class", setOf("quarter"))!!
        val g = read(out).single()
        assertEquals("Nom d'un Quartier", g.name); assertEquals("7", g.rank); assertEquals("quarter", g.cls)
    }

    @Test fun aFailedChildLeavesTheOthers() {
        val out = PlaceTileMerge.mergeUp(arrayOf(null, tile(listOf(P(100, 100, "quarter", "Kept", 1))), byteArrayOf(1, 2, 3, 4, 5), null), "place", "class", setOf("quarter"))
        assertNotNull(out)
        assertEquals(listOf("Kept"), read(out!!).map { it.name })
    }

    @Test fun nothingReadableIsNullAndNothingKeptIsEmpty() {
        assertNull(PlaceTileMerge.mergeUp(arrayOf(null, null, null, null), "place", "class", setOf("quarter")))
        val out = PlaceTileMerge.mergeUp(arrayOf(tile(listOf(P(1, 1, "suburb", "S", 1))), null, null, null), "place", "class", setOf("quarter"))
        assertNotNull(out)
        assertTrue(out!!.isEmpty())
    }

    @Test fun pointsInTheChildBufferAreDroppedSoNoPointRepeats() {
        val out = PlaceTileMerge.mergeUp(arrayOf(tile(listOf(P(-50, 10, "quarter", "Left", 1), P(4100, 10, "quarter", "Right", 1), P(20, 20, "quarter", "In", 1))), null, null, null), "place", "class", setOf("quarter"))!!
        assertEquals(listOf("In"), read(out).map { it.name })
    }
}
