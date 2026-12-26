package app.vela.core.tiles

import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MvtCutterTest {

    // ---------- a tiny MVT writer for fixtures ----------
    private class F(val id: Long, val type: Int, val tags: IntArray, val parts: List<IntArray>)

    private fun Out() = MvtCutter.Out()

    private fun zze(v: Int) = (v shl 1) xor (v shr 31)

    private fun geometry(type: Int, parts: List<IntArray>): IntArray {
        val g = ArrayList<Int>(); var cx = 0; var cy = 0
        if (type == 1) {
            val n = parts.sumOf { it.size / 2 }
            g += 1 or (n shl 3)
            for (p in parts) { var i = 0; while (i < p.size) { g += zze(p[i] - cx); g += zze(p[i + 1] - cy); cx = p[i]; cy = p[i + 1]; i += 2 } }
            return g.toIntArray()
        }
        for (p in parts) {
            g += 1 or (1 shl 3); g += zze(p[0] - cx); g += zze(p[1] - cy); cx = p[0]; cy = p[1]
            g += 2 or ((p.size / 2 - 1) shl 3)
            var i = 2; while (i < p.size) { g += zze(p[i] - cx); g += zze(p[i + 1] - cy); cx = p[i]; cy = p[i + 1]; i += 2 }
            if (type == 3) g += 7 or (1 shl 3)
        }
        return g.toIntArray()
    }

    private fun str(field: Int, s: String, o: MvtCutter.Out) { val b = s.toByteArray(); o.varint(((field shl 3) or 2).toLong()); o.varint(b.size.toLong()); o.raw(b, 0, b.size) }

    private fun layer(name: String, keys: List<String>, values: List<String>, feats: List<F>, extent: Int = 4096): MvtCutter.Out {
        val l = Out()
        l.varint((15 shl 3).toLong()); l.varint(2)
        str(1, name, l)
        for (f in feats) {
            val fo = Out()
            fo.varint((1 shl 3).toLong()); fo.varint(f.id)
            if (f.tags.isNotEmpty()) { val t = Out(); f.tags.forEach { t.varint(it.toLong()) }; fo.field(2, t) }
            fo.varint((3 shl 3).toLong()); fo.varint(f.type.toLong())
            val g = Out(); geometry(f.type, f.parts).forEach { g.varint(it.toLong() and 0xffffffffL) }; fo.field(4, g)
            l.field(2, fo)
        }
        for (k in keys) str(3, k, l)
        for (v in values) { val vo = Out(); str(1, v, vo); l.field(4, vo) }
        l.varint((5 shl 3).toLong()); l.varint(extent.toLong())
        return l
    }

    private fun tile(vararg layers: MvtCutter.Out): ByteArray { val t = Out(); layers.forEach { t.field(3, it) }; return t.bytes() }

    // ---------- reading the output ----------
    private fun readString(src: ByteArray, from: Int, to: Int): String {
        // field 3 key: tag, len, bytes
        var p = from + 1; var len = 0; var s = 0
        while (true) { val c = src[p++].toInt() and 0xff; len = len or ((c and 0x7f) shl s); if (c < 0x80) break; s += 7 }
        return String(src, p, len)
    }

    private fun keyNames(l: MvtCutter.Layer) = l.keyOff.indices.map { readString(l.src, l.keyOff[it], l.keyEnd[it]) }

    private fun valueStrings(l: MvtCutter.Layer) = l.valOff.indices.map {
        // value message: tag(4), len, then field 1 string
        var p = l.valOff[it] + 1; while (l.src[p].toInt() and 0x80 != 0) p++; p++
        readString(l.src, p, l.valEnd[it])
    }

    private fun parts(f: MvtCutter.Feat): List<List<Int>> {
        val out = ArrayList<List<Int>>(); var s = 0
        for (e in f.partEnd) { out += f.xy.slice(s until e); s = e }
        return out
    }

    private fun one(t: ByteArray, d: Int, ox: Int, oy: Int, buffer: Int = MvtCutter.DEFAULT_BUFFER) = MvtCutter.cutOne(t, d, ox, oy, buffer)!!
    private fun all(t: ByteArray, d: Int, buffer: Int = MvtCutter.DEFAULT_BUFFER) = MvtCutter.cut(t, d, buffer)!!
    private fun levels(t: ByteArray, d: Int) = MvtCutter.cutLevels(t, d)!!

    @Test fun oversizedOrMalformedParentIsRefused() {
        // a gzip body that unpacks past the cap: 9 MB of zeros packs into a few KB
        val bo = ByteArrayOutputStream(); GZIPOutputStream(bo).use { it.write(ByteArray(MvtCutter.MAX_TILE_BYTES + (1 shl 20))) }
        assertTrue(bo.size() < 100_000)
        assertEquals(null, MvtCutter.cutLevels(bo.toByteArray(), 2))
        assertEquals(null, MvtCutter.cut(ByteArray(MvtCutter.MAX_TILE_BYTES + 1), 1))
        // a layer field whose length runs past the end of the body
        assertEquals(null, MvtCutter.cutOne(byteArrayOf(0x1a, 0x7f, 0x01), 1, 0, 0))
        // broken gzip
        assertEquals(null, MvtCutter.cutOne(byteArrayOf(0x1f, 0x8b.toByte(), 0x08, 0x00, 0x01), 1, 0, 0))
    }

    // ---------- tests ----------

    @Test fun pointsGoToTheirChildOnlyWithBuffer() {
        val t = tile(layer("poi", listOf("name"), listOf("a", "b"), listOf(
            F(1, 1, intArrayOf(0, 0), listOf(intArrayOf(100, 100))),       // top-left child of z+1
            F(2, 1, intArrayOf(0, 1), listOf(intArrayOf(2040, 100))),      // 8 units left of the vertical split
        )))
        val kids = all(t, 1, buffer = 64)
        val tl = MvtCutter.parse(kids[0]).single()
        assertEquals(2, tl.feats.size) // the second point is inside the child plus its buffer: (2040*2 = 4080) < 4096
        assertEquals(listOf(200, 200), parts(tl.feats[0])[0])
        val tr = MvtCutter.parse(kids[1]).single()
        // in the right child the second point sits at (2040-2048)*2 = -16, inside a 64 buffer; the first is far out
        assertEquals(1, tr.feats.size)
        assertEquals(listOf(-16, 200), parts(tr.feats[0])[0])
        assertEquals(listOf("b"), valueStrings(tr))
        assertTrue(MvtCutter.parse(kids[2]).isEmpty())
        assertEquals(0, kids[3].size) // nothing there: an empty tile
    }

    @Test fun lineIsClippedAndSplitAtTheBoxEdges() {
        // a horizontal line across the whole parent at y = 1000, then a detour out of the top-left child and back
        val t = tile(layer("transportation", listOf("class"), listOf("primary"), listOf(
            F(7, 2, intArrayOf(0, 0), listOf(intArrayOf(0, 1000, 1000, 1000, 1000, 3000, 1500, 3000, 1500, 1000, 4000, 1000))),
        )))
        val tl = MvtCutter.parse(one(t, 1, 0, 0, buffer = 0)).single()
        val p = parts(tl.feats.single())
        // child coords = parent * 2; the box is 0..4096 so x 2048 parent = 4096 child is the right edge, y 2048 the bottom
        assertEquals(2, p.size)
        assertEquals(listOf(0, 2000, 2000, 2000, 2000, 4096), p[0])
        assertEquals(listOf(3000, 4096, 3000, 2000, 4096, 2000), p[1])
        assertEquals(7L, tl.featId(0))
    }

    @Test fun polygonWithHoleKeepsWindingAndHole() {
        // exterior clockwise in y-down (positive area), a hole wound the other way inside the top-left child
        val ext = intArrayOf(500, 500, 3500, 500, 3500, 3500, 500, 3500)
        val hole = intArrayOf(800, 800, 800, 1200, 1200, 1200, 1200, 800)
        val t = tile(layer("building", emptyList(), emptyList(), listOf(F(3, 3, IntArray(0), listOf(ext, hole)))))
        val tl = MvtCutter.parse(one(t, 1, 0, 0, buffer = 0)).single()
        val rings = parts(tl.feats.single())
        assertEquals(2, rings.size)
        assertTrue(MvtCutter.ringArea(rings[0].toIntArray(), 0, rings[0].size) > 0)
        assertTrue(MvtCutter.ringArea(rings[1].toIntArray(), 0, rings[1].size) < 0)
        // exterior clipped to the child box: corners (1000,1000) .. (4096,4096)
        val xs = rings[0].filterIndexed { i, _ -> i % 2 == 0 }; val ys = rings[0].filterIndexed { i, _ -> i % 2 == 1 }
        assertEquals(1000, xs.min()); assertEquals(4096, xs.max()); assertEquals(1000, ys.min()); assertEquals(4096, ys.max())
        assertEquals(listOf(1600, 1600, 1600, 2400, 2400, 2400, 2400, 1600), rings[1])
        // bottom-right child: the exterior only, the hole is elsewhere
        val br = MvtCutter.parse(one(t, 1, 1, 1, buffer = 0)).single()
        assertEquals(1, parts(br.feats.single()).size)
    }

    @Test fun polygonOutsideIsDroppedWithItsHoles() {
        val ext = intArrayOf(2500, 2500, 3500, 2500, 3500, 3500, 2500, 3500)
        val hole = intArrayOf(2700, 2700, 2700, 2900, 2900, 2900, 2900, 2700)
        val t = tile(layer("landuse", emptyList(), emptyList(), listOf(F(9, 3, IntArray(0), listOf(ext, hole)))))
        assertEquals(0, one(t, 1, 0, 0, buffer = 64).size)
    }

    @Test fun attributesLayerNameAndExtentSurviveAndTablesShrink() {
        val t = tile(
            layer("place", listOf("name", "class", "rank"), listOf("Davis", "city", "unused"), listOf(
                F(11, 1, intArrayOf(0, 0, 1, 1), listOf(intArrayOf(10, 10))),
                F(12, 1, intArrayOf(0, 2), listOf(intArrayOf(4000, 4000))),
            ), extent = 4096),
            layer("water", emptyList(), emptyList(), listOf(F(13, 3, IntArray(0), listOf(intArrayOf(0, 0, 4096, 0, 4096, 4096, 0, 4096))))),
        )
        val kid = MvtCutter.parse(one(t, 2, 0, 0))
        assertEquals(2, kid.size)
        val place = kid[0]
        assertEquals(listOf("name", "class"), keyNames(place))
        assertEquals(listOf("Davis", "city"), valueStrings(place))
        assertArrayEquals(intArrayOf(0, 0, 1, 1), place.feats.single().tags)
        assertEquals(4096, place.extent)
        assertEquals("place", place.name())
        assertEquals("water", kid[1].name())
    }

    @Test fun everyPointInsideTheParentLandsInExactlyOneChild() {
        val rnd = java.util.Random(4)
        val pts = (0 until 400).map { intArrayOf(rnd.nextInt(4096), rnd.nextInt(4096)) }
        val t = tile(layer("housenumber", emptyList(), emptyList(), pts.mapIndexed { i, p -> F(i.toLong(), 1, IntArray(0), listOf(p)) }))
        for (d in 1..2) {
            var n = 0
            for (k in all(t, d, buffer = 128)) for (l in MvtCutter.parse(k)) for (f in l.feats) {
                val x = f.xy[0]; val y = f.xy[1]
                if (x in 0 until 4096 && y in 0 until 4096) n++
            }
            assertEquals(400, n)
        }
    }

    @Test fun gzipParentAndLevelsAgree() {
        val t = tile(layer("poi", listOf("name"), listOf("a"), listOf(F(1, 1, intArrayOf(0, 0), listOf(intArrayOf(3000, 3000))))))
        val bo = ByteArrayOutputStream(); GZIPOutputStream(bo).use { it.write(t) }
        val levels = levels(bo.toByteArray(), 2)
        assertEquals(4, levels[0].size); assertEquals(16, levels[1].size)
        assertArrayEquals(one(t, 1, 1, 1), levels[0][3])
        assertArrayEquals(one(t, 2, 2, 2), levels[1][10])
        val parsed = MvtCutter.open(bo.toByteArray())!!
        assertArrayEquals(levels[1][10], parsed.cut(2)!![10])
        assertArrayEquals(levels[0][3], parsed.cut(1)!![3])
    }

    private fun MvtCutter.Layer.name(): String {
        var p = 0
        while (p < head.size) {
            val key = head[p].toInt(); p++
            if (key == (1 shl 3 or 2)) return readString(head, p - 1, head.size)
            if (key and 7 == 0) { while (head[p].toInt() and 0x80 != 0) p++; p++ } else { var len = 0; var s = 0; while (true) { val c = head[p++].toInt() and 0xff; len = len or ((c and 0x7f) shl s); if (c < 0x80) break; s += 7 }; p += len }
        }
        return ""
    }

    private fun MvtCutter.Layer.featId(i: Int): Long {
        val h = feats[i].head
        assertEquals(1 shl 3, h[0].toInt())
        return h[1].toLong()
    }

    @Test fun oneChildAloneIsTheSameAndANameReachesOverTheEdge() {
        val road = F(1, 2, intArrayOf(0, 0), listOf(intArrayOf(0, 100, 4096, 100)))
        val t = tile(layer("transportation", listOf("class"), listOf("minor"), listOf(road)), layer("transportation_name", listOf("name"), listOf("F St"), listOf(road)))
        val p = checkNotNull(MvtCutter.open(t))
        val whole = all(t, 2)
        for (i in whole.indices) assertArrayEquals(whole[i], p.child(2, i % 4, i / 4))
        val (roads, names) = MvtCutter.parse(checkNotNull(p.child(2, 1, 0, wide = mapOf("transportation_name" to 640)))).map { it.feats.single() }
        assertEquals(listOf(-128, 4096 + 128), listOf(roads.minX, roads.maxX))
        assertEquals(listOf(-640, 4096 + 640), listOf(names.minX, names.maxX))
    }
}
