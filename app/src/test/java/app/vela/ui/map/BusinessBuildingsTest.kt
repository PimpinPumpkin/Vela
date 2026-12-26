package app.vela.ui.map

import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which buildings of a tile hold a business: those with a business point of the same tile inside. */
class BusinessBuildingsTest {
    private fun varint(v: Int) = ByteArrayOutputStream().apply { var n = v; while (n > 127) { write((n and 127) or 128); n = n ushr 7 }; write(n) }.toByteArray()
    private fun msg(field: Int, b: ByteArray) = varint((field shl 3) or 2) + varint(b.size) + b
    private fun zig(v: Int) = (v shl 1) xor (v shr 31)
    private fun geometry(vararg n: Int) = msg(4, n.fold(ByteArray(0)) { a, v -> a + varint(v) })
    private fun square(x: Int, y: Int, side: Int) = msg(2, geometry(9, zig(x), zig(y), 26, zig(side), 0, 0, zig(side), zig(-side), 0, 15))
    private fun point(x: Int, y: Int, cls: Int) = msg(2, msg(2, varint(0) + varint(cls)) + geometry(9, zig(x), zig(y)))
    private fun layer(name: String, vararg parts: ByteArray) = msg(3, msg(1, name.toByteArray()) + parts.fold(ByteArray(0)) { a, b -> a + b })
    private fun value(s: String) = msg(4, msg(1, s.toByteArray()))
    private fun count(s: String) = Regex("\"Feature\"").findAll(s).count()

    private val pois = arrayOf(msg(3, "class".toByteArray()), value("restaurant"), value("parking"))

    @Test fun `a building with a business in it is one and its neighbor is not`() {
        val tile = layer("building", square(100, 100, 50), square(300, 100, 50)) + layer("poi", *pois, point(120, 130, 0))
        val out = BusinessBuildings.features(tile, 2651, 6288)
        assertEquals(1, count(out))
        assertTrue(out, out.contains("[-121.7")) // tile 14/2651/6288 is at 38.5 north, 121.7 west
        assertTrue(out, out.contains(",38.5"))
    }

    @Test fun `parking does not make a building one`() {
        val tile = layer("building", square(100, 100, 50)) + layer("poi", *pois, point(120, 130, 1))
        assertEquals("", BusinessBuildings.features(tile, 2651, 6288))
    }

    @Test fun `a building cut by the tile edge stays plain`() {
        val tile = layer("building", square(-20, 100, 50)) + layer("poi", *pois, point(10, 130, 0))
        assertEquals("", BusinessBuildings.features(tile, 2651, 6288))
    }

    @Test fun `a tile without businesses says nothing`() {
        assertEquals("", BusinessBuildings.features(layer("building", square(100, 100, 50)), 2651, 6288))
        assertEquals("", BusinessBuildings.features(ByteArray(0), 2651, 6288))
    }
}
