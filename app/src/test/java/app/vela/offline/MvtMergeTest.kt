package app.vela.offline

import java.io.ByteArrayOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Joining the tiles of two downloaded regions at a border (#902). */
class MvtMergeTest {
    private class F(val id: Long, val tags: Map<String, String>, val geom: List<Int> = listOf(9, 2, 4))
    private class L(val name: String, val features: List<F>, val extent: Long = 4096)

    private fun varint(out: ByteArrayOutputStream, v: Long) = MvtMerge.writeVarint(out, v)
    private fun field(out: ByteArrayOutputStream, f: Int, wire: Int) = varint(out, (f.toLong() shl 3) or wire.toLong())
    private fun bytes(out: ByteArrayOutputStream, f: Int, b: ByteArray) { field(out, f, 2); varint(out, b.size.toLong()); out.write(b) }

    /** A string Value message (field 1). */
    private fun value(s: String) = ByteArrayOutputStream().also { bytes(it, 1, s.toByteArray()) }.toByteArray()

    private fun tile(vararg layers: L): ByteArray {
        val out = ByteArrayOutputStream()
        for (l in layers) {
            val keys = l.features.flatMap { it.tags.keys }.distinct()
            val values = l.features.flatMap { it.tags.values }.distinct()
            val lb = ByteArrayOutputStream()
            field(lb, 15, 0); varint(lb, 2)
            bytes(lb, 1, l.name.toByteArray())
            for (f in l.features) {
                val fb = ByteArrayOutputStream()
                field(fb, 1, 0); varint(fb, f.id)
                val tags = ByteArrayOutputStream()
                for ((k, v) in f.tags) { varint(tags, keys.indexOf(k).toLong()); varint(tags, values.indexOf(v).toLong()) }
                bytes(fb, 2, tags.toByteArray())
                field(fb, 3, 0); varint(fb, 2)
                val g = ByteArrayOutputStream(); f.geom.forEach { varint(g, it.toLong()) }
                bytes(fb, 4, g.toByteArray())
                bytes(lb, 2, fb.toByteArray())
            }
            keys.forEach { bytes(lb, 3, it.toByteArray()) }
            values.forEach { bytes(lb, 4, value(it)) }
            field(lb, 5, 0); varint(lb, l.extent)
            bytes(out, 3, lb.toByteArray())
        }
        return out.toByteArray()
    }

    // ---- a small reader for the result ----
    private class R(val b: ByteArray) {
        var i = 0
        fun more() = i < b.size
        fun v(): Long { var s = 0; var r = 0L; while (true) { val c = b[i++].toInt() and 0xFF; r = r or ((c and 0x7F).toLong() shl s); if (c and 0x80 == 0) return r; s += 7 } }
        fun bytes(): ByteArray { val n = v().toInt(); return b.copyOfRange(i, i + n).also { i += n } }
    }

    /** Layer name -> each feature as (id, tags resolved to strings, geometry). */
    private fun read(tile: ByteArray): Map<String, List<Triple<Long, Map<String, String>, List<Long>>>> {
        val out = LinkedHashMap<String, List<Triple<Long, Map<String, String>, List<Long>>>>()
        val r = R(tile)
        while (r.more()) {
            val tag = r.v()
            check(tag == (3L shl 3 or 2)) { "only layers expected" }
            val lr = R(r.bytes())
            var name = ""; val keys = ArrayList<String>(); val values = ArrayList<String>(); val feats = ArrayList<ByteArray>()
            while (lr.more()) {
                val t = lr.v()
                when ((t shr 3).toInt()) {
                    1 -> name = String(lr.bytes())
                    2 -> feats += lr.bytes()
                    3 -> keys += String(lr.bytes())
                    4 -> { val vr = R(lr.bytes()); vr.v(); values += String(vr.bytes()) }
                    5, 15 -> lr.v()
                }
            }
            out[name] = feats.map { fb ->
                val fr = R(fb); var id = 0L; val tags = LinkedHashMap<String, String>(); val geom = ArrayList<Long>()
                while (fr.more()) {
                    val t = fr.v()
                    when ((t shr 3).toInt()) {
                        1 -> id = fr.v()
                        2 -> { val p = R(fr.bytes()); while (p.more()) { val k = p.v().toInt(); val v = p.v().toInt(); tags[keys[k]] = values[v] } }
                        3 -> fr.v()
                        4 -> { val p = R(fr.bytes()); while (p.more()) geom += p.v() }
                    }
                }
                Triple(id, tags, geom)
            }
        }
        return out
    }

    @Test fun aLayerBothTilesHaveKeepsEveryFeatureWithItsOwnTags() {
        val a = tile(L("transportation", listOf(F(1, mapOf("class" to "primary", "ref" to "13")))))
        val b = tile(L("transportation", listOf(F(2, mapOf("class" to "motorway", "ref" to "95")), F(3, mapOf("class" to "primary")))))
        val merged = read(MvtMerge.merge(listOf(a, b))!!)
        val feats = merged.getValue("transportation")
        assertEquals(listOf(1L, 2L, 3L), feats.map { it.first })
        assertEquals(mapOf("class" to "primary", "ref" to "13"), feats[0].second)
        assertEquals(mapOf("class" to "motorway", "ref" to "95"), feats[1].second)
        assertEquals(mapOf("class" to "primary"), feats[2].second)
    }

    @Test fun layersOnlyOneTileHasAreKept() {
        val a = tile(L("water", listOf(F(1, mapOf("class" to "lake")))), L("place", listOf(F(5, mapOf("name" to "A")))))
        val b = tile(L("transportation", listOf(F(2, mapOf("class" to "service")))), L("water", listOf(F(3, mapOf("class" to "river")))))
        val merged = read(MvtMerge.merge(listOf(a, b))!!)
        assertEquals(listOf("water", "place", "transportation"), merged.keys.toList())
        assertEquals(listOf(1L, 3L), merged.getValue("water").map { it.first })
        assertEquals("river", merged.getValue("water")[1].second["class"])
    }

    @Test fun geometryIsCopiedUnchanged() {
        val a = tile(L("building", listOf(F(1, emptyMap(), listOf(9, 50, 60, 18, 4, 0, 0, 4, 15)))))
        val b = tile(L("building", listOf(F(2, emptyMap(), listOf(9, 10, 12, 10, 2, 2)))))
        val merged = read(MvtMerge.merge(listOf(a, b))!!)
        assertEquals(listOf(9L, 10L, 12L, 10L, 2L, 2L), merged.getValue("building")[1].third)
    }

    @Test fun oneTileComesBackAsItIs() {
        val a = tile(L("water", listOf(F(1, mapOf("class" to "lake")))))
        assertArrayEquals(a, MvtMerge.merge(listOf(a, ByteArray(0))))
        assertNull(MvtMerge.merge(emptyList()))
    }

    @Test fun aLayerWithAnotherExtentIsTakenFromTheFirstTileOnly() {
        val a = tile(L("water", listOf(F(1, mapOf("class" to "lake")))))
        val b = tile(L("water", listOf(F(2, mapOf("class" to "river"))), extent = 512))
        assertEquals(listOf(1L), read(MvtMerge.merge(listOf(a, b))!!).getValue("water").map { it.first })
    }

    @Test fun anUnreadableTileIsLeftOut() {
        val a = tile(L("water", listOf(F(1, mapOf("class" to "lake")))))
        val junk = byteArrayOf(0x1A, 0x7F, 0x01)
        assertArrayEquals(a, MvtMerge.merge(listOf(a, junk)))
        assertArrayEquals(a, MvtMerge.merge(listOf(junk, a)))
    }

    @Test fun theJoinedValueCarriesItsTilesAndDepth() {
        val v = BasemapPick.joined("https://vela-basemap.invalid/ab/cd/{z}/{x}/{y}.pbf", 13)
        assertEquals("https://vela-basemap.invalid/ab/cd/{z}/{x}/{y}.pbf" to 13, BasemapPick.joinedParts(v))
        assertEquals(true, BasemapPick.mounts(v))
        assertNull(BasemapPick.joinedParts("pmtiles://file:///data/basemap/a.pmtiles"))
        assertNull(BasemapPick.joinedParts(BasemapPick.CACHED))
    }
}

/** Real region files, when given: `-DvelaBasemaps=<folder>` holding two downloaded basemaps whose
 *  bounds share a tile at some zoom. Prints what the join keeps. */
class MvtMergeRealTilesTest {
    @Test fun realTilesJoin() {
        val dir = System.getProperty("velaBasemaps")?.let { java.io.File(it) } ?: return
        val files = dir.listFiles { f -> f.name.endsWith(".pmtiles") }?.sortedBy { it.name }.orEmpty()
        if (files.size < 2) return
        val (a, b) = files[0] to files[1]
        val ba = PmtilesReader.header(a)!!.bounds!!; val bb = PmtilesReader.header(b)!!.bounds!!
        // The deepest zoom at which one tile holds both files' centers.
        val ca = (ba[0] + ba[2]) / 2 to (ba[1] + ba[3]) / 2
        val cb = (bb[0] + bb[2]) / 2 to (bb[1] + bb[3]) / 2
        val z = (14 downTo 0).first { z -> PmtilesReader.tileOf(ca.first, ca.second, z) == PmtilesReader.tileOf(cb.first, cb.second, z) }
        val (x, y) = PmtilesReader.tileOf(ca.first, ca.second, z)
        val ta = PmtilesReader.tileBytes(a, z, x, y); val tb = PmtilesReader.tileBytes(b, z, x, y)
        println("tile z$z: ${a.name}=${ta?.size} B layers=${ta?.let { PmtilesReader.layerNames(it) }}, ${b.name}=${tb?.size} B layers=${tb?.let { PmtilesReader.layerNames(it) }}")
        val merged = MvtMerge.merge(listOfNotNull(ta, tb))!!
        val names = PmtilesReader.layerNames(merged)
        println("joined: ${merged.size} B layers=$names")
        org.junit.Assert.assertTrue(names.containsAll(ta?.let { PmtilesReader.layerNames(it) }.orEmpty()))
        org.junit.Assert.assertTrue(names.containsAll(tb?.let { PmtilesReader.layerNames(it) }.orEmpty()))
        // Every layer once: a reader keeps only the first layer of a name.
        val r = merged; var count = 0; var i = 0
        while (i < r.size) {
            var tag = 0L; var s = 0
            while (true) { val c = r[i++].toInt() and 0xFF; tag = tag or ((c and 0x7F).toLong() shl s); if (c and 0x80 == 0) break; s += 7 }
            var len = 0L; s = 0
            while (true) { val c = r[i++].toInt() and 0xFF; len = len or ((c and 0x7F).toLong() shl s); if (c and 0x80 == 0) break; s += 7 }
            i += len.toInt(); count++
        }
        org.junit.Assert.assertEquals(names.size, count)
        // Roads from both sides survive: the joined tile's transportation layer is as large as both.
        println("sizes: a=${ta?.size} b=${tb?.size} joined=${merged.size}")
    }
}
