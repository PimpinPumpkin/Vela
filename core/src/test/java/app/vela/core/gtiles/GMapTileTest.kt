package app.vela.core.gtiles

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The map tiles [GMapTile] writes, read back by hand. */
class GMapTileTest {
    /** Fields of one protocol buffer message: number to value (Long, or the bytes of a sub-message). */
    private fun fields(b: ByteArray): List<Pair<Int, Any>> {
        var i = 0
        fun varint(): Long {
            var v = 0L
            var shift = 0
            while (true) {
                val c = b[i++].toInt()
                v = v or ((c and 0x7f).toLong() shl shift)
                if (c >= 0) return v
                shift += 7
            }
        }
        val out = ArrayList<Pair<Int, Any>>()
        while (i < b.size) {
            val key = varint().toInt()
            out += if (key and 7 == 0) (key shr 3) to varint() else {
                val n = varint().toInt()
                (key shr 3) to b.copyOfRange(i, i + n).also { i += n }
            }
        }
        return out
    }

    /** Each feature's rings as point lists, in tile units. */
    private fun rings(tile: ByteArray): List<List<List<Pair<Int, Int>>>> {
        val layer = fields(fields(tile).single().second as ByteArray)
        return layer.filter { it.first == 2 }.map { f ->
            val commands = ArrayList<Long>()
            val g = fields(f.second as ByteArray).first { it.first == 4 }.second as ByteArray
            var i = 0
            while (i < g.size) {
                var v = 0L
                var shift = 0
                while (true) {
                    val c = g[i++].toInt()
                    v = v or ((c and 0x7f).toLong() shl shift)
                    if (c >= 0) break
                    shift += 7
                }
                commands += v
            }
            val out = ArrayList<List<Pair<Int, Int>>>()
            var ring = ArrayList<Pair<Int, Int>>()
            var x = 0
            var y = 0
            var k = 0
            while (k < commands.size) {
                val op = (commands[k] and 7).toInt()
                val n = (commands[k++] shr 3).toInt()
                if (op == 7) {
                    out += ring
                    ring = ArrayList()
                    continue
                }
                repeat(n) {
                    val dx = commands[k++]
                    val dy = commands[k++]
                    x += ((dx shr 1) xor -(dx and 1)).toInt()
                    y += ((dy shr 1) xor -(dy and 1)).toInt()
                    ring.add(x to y)
                }
            }
            out
        }
    }

    private fun area(r: List<Pair<Int, Int>>) = r.indices.sumOf { i ->
        val (ax, ay) = r[i]
        val (bx, by) = r[(i + 1) % r.size]
        ax.toLong() * by - bx.toLong() * ay
    }

    @Test fun `a hole is wound against its outer ring, however it came`() {
        val outer = intArrayOf(100, 100, 100, 900, 900, 900, 900, 100) // counter clockwise in y down
        val hole = intArrayOf(300, 300, 300, 500, 500, 500, 500, 300) // the same way round
        val tile = GMapTile.make(15, 10, 20, listOf(GShapes(15, 10, 20, 4096, listOf(GShapes.Shape("PARK", 3, listOf(outer, hole))))))
        val (o, h) = rings(tile).single()
        assertTrue(area(o) > 0)
        assertTrue(area(h) < 0)
        assertTrue("4096 units wide become 8192", o.contains(200 to 200) && o.contains(1800 to 1800))
    }

    @Test fun `a shape goes into the tiles it reaches, cut at their rim`() {
        val wide = GShapes(15, 10, 20, 4096, listOf(GShapes.Shape("TOWN", 3, listOf(intArrayOf(0, 0, 4096, 0, 4096, 4096, 0, 4096)))))
        val child = rings(GMapTile.make(16, 21, 40, listOf(wide))).single().single() // the right half
        assertEquals("cut at the rim", -256, child.minOf { it.first })
        assertEquals(8192, child.maxOf { it.first })
        assertEquals("far away: nothing", 0, GMapTile.make(16, 40, 40, listOf(wide)).size)
    }
}
