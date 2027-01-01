package app.vela.core.traffic

import app.vela.core.util.MvtLines
import app.vela.core.util.MvtWriter
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.zip.CRC32
import java.util.zip.Deflater
import kotlin.math.abs
import kotlin.math.hypot
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TrafficLinesTest {
    private val green = 0xff16e098.toInt()
    private val greenEdge = 0xff049c65.toInt()
    private val yellow = 0xffffcf43.toInt()
    private val yellowEdge = 0xfff3bf23.toInt()
    private val red = 0xfff34d41.toInt()
    private val jam = 0xffa82626.toInt()
    private val jamEdge = 0xff712222.toInt()

    private val size = 256

    /** A picture with bands painted as Google paints them: a core and a darker edge. */
    private inner class Paint {
        val px = IntArray(size * size)
        fun band(x0: Float, y0: Float, x1: Float, y1: Float, wide: Float, core: Int, edge: Int) = apply {
            val len = hypot(x1 - x0, y1 - y0)
            val ux = (x1 - x0) / len; val uy = (y1 - y0) / len
            for (y in 0 until size) for (x in 0 until size) {
                val along = (x - x0) * ux + (y - y0) * uy
                val off = abs((y - y0) * ux - (x - x0) * uy)
                if (along < 0 || along > len) continue
                if (off <= wide / 2 - 1) px[y * size + x] = core else if (off <= wide / 2) px[y * size + x] = edge
            }
        }
        fun picture() = TrafficPicture(size).also { p ->
            for (y in 0 until size) p.put(px.copyOfRange(y * size, (y + 1) * size), 0, y, size)
        }
    }

    private fun road(rank: Int, oneWay: Boolean, vararg xy: Float, ramp: Boolean = false) = TrafficLines.Road(
        rank, ramp, oneWay, FloatArray(xy.size / 2) { xy[2 * it] }, FloatArray(xy.size / 2) { xy[2 * it + 1] },
    )
    private fun match(p: Paint, vararg r: TrafficLines.Road) = TrafficLines.match(r.toList(), p.picture(), 14, 6286)
    private fun length(q: TrafficLines.Piece) = (1 until q.x.size).sumOf { hypot(q.x[it] - q.x[it - 1], q.y[it] - q.y[it - 1]).toDouble() }

    @Test fun `each color Google paints reads as its level, its edge as an edge`() {
        assertEquals(TrafficPicture.FREE, TrafficPicture.classify(green))
        assertEquals(TrafficPicture.FREE + TrafficPicture.EDGE, TrafficPicture.classify(greenEdge))
        assertEquals(TrafficPicture.SLOW, TrafficPicture.classify(yellow))
        assertEquals(TrafficPicture.SLOW + TrafficPicture.EDGE, TrafficPicture.classify(yellowEdge))
        assertEquals(TrafficPicture.HEAVY, TrafficPicture.classify(red))
        assertEquals(TrafficPicture.HEAVY + TrafficPicture.EDGE, TrafficPicture.classify(0xff98413a.toInt()))
        assertEquals(TrafficPicture.JAM, TrafficPicture.classify(jam))
        assertEquals(TrafficPicture.JAM + TrafficPicture.EDGE, TrafficPicture.classify(jamEdge))
    }

    /** A PNG [n] wide with a color table, its rows filtered in all five ways in turn, its data in two pieces. */
    private fun png(n: Int, table: IntArray, at: (x: Int, y: Int) -> Int, kind: Int = 3): ByteArray {
        val raw = ByteArray(n * (n + 1))
        for (y in 0 until n) {
            val f = y % 5
            raw[y * (n + 1)] = f.toByte()
            for (x in 0 until n) {
                fun p(dx: Int, dy: Int) = if (x - dx < 0 || y - dy < 0) 0 else at(x - dx, y - dy)
                val a = p(1, 0); val b = p(0, 1); val c = p(1, 1)
                val guess = when (f) {
                    1 -> a
                    2 -> b
                    3 -> (a + b) / 2
                    4 -> { val e = a + b - c; listOf(a, b, c).minBy { abs(e - it) } }
                    else -> 0
                }
                raw[y * (n + 1) + 1 + x] = (at(x, y) - guess).toByte()
            }
        }
        val packed = ByteArray(raw.size + 1000).let { b -> Deflater().run { setInput(raw); finish(); b.copyOf(deflate(b)) } }
        val out = ByteArrayOutputStream(); val d = DataOutputStream(out)
        d.writeLong(-0x76afb1b8f2f5e5f6L)
        fun chunk(name: String, body: ByteArray) {
            d.writeInt(body.size); d.writeBytes(name); d.write(body)
            d.writeInt(CRC32().run { update(name.toByteArray()); update(body); value.toInt() })
        }
        chunk("IHDR", ByteArrayOutputStream().also { DataOutputStream(it).run { writeInt(n); writeInt(n); write(byteArrayOf(8, kind.toByte(), 0, 0, 0)) } }.toByteArray())
        chunk("PLTE", ByteArray(table.size * 3) { (table[it / 3] shr (16 - 8 * (it % 3))).toByte() })
        chunk("tRNS", ByteArray(table.size) { (table[it] ushr 24).toByte() })
        chunk("IDAT", packed.copyOf(packed.size / 3)); chunk("IDAT", packed.copyOfRange(packed.size / 3, packed.size))
        chunk("IEND", ByteArray(0))
        return out.toByteArray()
    }

    @Test fun `a picture read through its color table is the one read pixel by pixel`() {
        val table = intArrayOf(0, green, greenEdge, yellow, yellowEdge, red, jam, jamEdge, -1, 0x20a82626, 0x7016e098)
        val n = 64
        fun at(x: Int, y: Int) = (x * 7 + y * y * 3 + x * y / 5) % table.size
        val quick = TrafficPicture(2 * n); val slow = TrafficPicture(2 * n)
        assertTrue(quick.putPng(png(n, table, ::at), n, n, n))
        for (y in 0 until n) slow.put(IntArray(n) { table[at(it, y)] }, n, n + y, n)
        for (y in 0 until 2 * n) for (x in 0 until 2 * n) assertEquals("$x, $y", slow.at(x, y), quick.at(x, y))
    }

    @Test fun `reusing a picture clears traffic from every quarter including transparent pixels`() {
        val pic = TrafficPicture(32)
        for (color in listOf(green, 0)) {
            val tile = png(16, intArrayOf(color), { _, _ -> 0 })
            for (y in 0..16 step 16) for (x in 0..16 step 16) assertTrue(pic.putPng(tile, x, y, 16))
            val expected = TrafficPicture.classify(color)
            for (y in 0..31) for (x in 0..31) assertEquals(expected, pic.at(x, y))
        }
    }

    @Test fun `a picture of another kind, another size or cut short is refused`() {
        val whole = png(64, intArrayOf(0, green), { x, _ -> x and 1 })
        assertTrue(!TrafficPicture(64).putPng(png(64, intArrayOf(0, green), { x, _ -> x and 1 }, kind = 0), 0, 0, 64))
        assertTrue(!TrafficPicture(128).putPng(whole, 0, 0, 128))
        assertTrue(!TrafficPicture(64).putPng(whole.copyOf(whole.size / 2), 0, 0, 64))
        assertTrue(!TrafficPicture(64).putPng(ByteArray(0), 0, 0, 64))
    }

    @Test fun `signs, white and see-through pixels are no band`() {
        for (c in listOf(0, 0x20a82626, -1, 0xff000000.toInt(), 0xffec1a1a.toInt())) assertEquals(0, TrafficPicture.classify(c))
    }

    @Test fun `the two directions of a road keep their own color and side`() {
        // Eastward road, so its right side is south, larger y.
        val p = Paint().band(0f, 123f, 256f, 123f, 7f, green, greenEdge).band(0f, 133f, 256f, 133f, 7f, jam, jamEdge)
        val got = match(p, road(3, false, 0f, 128f, 256f, 128f))
        assertEquals(setOf(1 to TrafficPicture.JAM, -1 to TrafficPicture.FREE), got.map { it.side to it.level }.toSet())
        got.forEach { assertEquals(256.0, length(it), 1.0) }
    }

    @Test fun `the line is cut where the color changes`() {
        val p = Paint().band(0f, 128f, 100f, 128f, 8f, green, greenEdge).band(100f, 128f, 256f, 128f, 8f, yellow, yellowEdge)
        val got = match(p, road(3, true, 0f, 128f, 256f, 128f)).sortedBy { it.x[0] }
        assertEquals(listOf(TrafficPicture.FREE, TrafficPicture.SLOW), got.map { it.level })
        assertEquals(100f, got[0].x.last(), 4f)
        assertEquals(got[0].x.last(), got[1].x.first(), 0.01f)
    }

    @Test fun `a road that only crosses a band takes no color from it`() {
        val p = Paint().band(0f, 128f, 256f, 128f, 18f, green, greenEdge)
        assertTrue(match(p, road(0, true, 0f, 128f, 256f, 128f), road(5, false, 128f, 0f, 128f, 256f)).all { it.rank == 0 })
        assertTrue(match(p, road(5, false, 60f, 0f, 190f, 256f)).isEmpty())
    }

    @Test fun `a street beside a motorway does not take the motorway's band`() {
        val p = Paint().band(0f, 128f, 256f, 128f, 18f, red, jamEdge)
        val got = match(p, road(0, true, 0f, 128f, 256f, 128f), road(5, false, 0f, 138f, 256f, 138f))
        assertEquals(listOf(0), got.map { it.rank })
    }

    @Test fun `of two roads side by side each takes its own band`() {
        val p = Paint().band(0f, 120f, 256f, 120f, 8f, green, greenEdge).band(0f, 131f, 256f, 131f, 8f, jam, jamEdge)
        val got = match(p, road(3, true, 0f, 120f, 256f, 120f), road(3, true, 256f, 131f, 0f, 131f))
        assertEquals(setOf(120f to TrafficPicture.FREE, 131f to TrafficPicture.JAM), got.map { it.y[0] to it.level }.toSet())
    }

    @Test fun `a stretch hidden by a road crossing over it is bridged`() {
        val p = Paint().band(0f, 128f, 256f, 128f, 7f, yellow, yellowEdge).band(128f, 0f, 128f, 256f, 20f, green, greenEdge)
        val got = match(p, road(3, true, 0f, 128f, 256f, 128f))
        assertEquals(1, got.size)
        assertEquals(TrafficPicture.SLOW, got[0].level)
        assertEquals(256.0, length(got[0]), 1.0)
    }

    @Test fun `a road the level above has no traffic on is new`() {
        // The tile above has a band across its middle. This tile is its lower left quarter.
        val above = Paint().band(0f, 160f, 256f, 160f, 8f, green, greenEdge).picture().mask().grown(1)
        fun new(y: Float) = TrafficLines.isNew(TrafficLines.Piece(1, 3, 0, true, floatArrayOf(0f, 256f), floatArrayOf(y, y)), above, 0, 1, size)
        assertEquals(false, new(64f)) // 128 + 64 / 2 = 160
        assertEquals(false, new(76f))
        assertEquals(true, new(160f))
        // A road that crosses the band is new, all but the crossing.
        assertEquals(true, TrafficLines.isNew(TrafficLines.Piece(1, 3, 0, true, floatArrayOf(90f, 90f), floatArrayOf(0f, 256f)), above, 0, 1, size))
    }

    @Test fun `a line runs on past the tile's edge with its color`() {
        val p = Paint().band(0f, 128f, 128f, 128f, 8f, green, greenEdge).band(128f, 128f, 256f, 128f, 8f, jam, jamEdge)
        val got = match(p, road(3, true, -100f, 128f, 356f, 128f)).sortedBy { it.x[0] }
        assertEquals(listOf(TrafficPicture.FREE, TrafficPicture.JAM), got.map { it.level })
        assertTrue("from ${got[0].x[0]}", got[0].x[0] in -40f..-15f)
        assertTrue("to ${got[1].x.last()}", got[1].x.last() in 271f..296f)
        // One that has no traffic at the edge gets none beyond it.
        val inside = match(Paint().band(60f, 128f, 200f, 128f, 8f, green, greenEdge), road(3, true, -100f, 128f, 356f, 128f)).single()
        assertTrue(inside.x[0] > 50f && inside.x.last() < 210f)
    }

    @Test fun `a mask knows the squares with traffic and grows them`() {
        val m = Paint().band(100f, 100f, 101f, 100f, 6f, green, greenEdge).picture().mask()
        assertEquals(true, m.at(100f, 100f))
        assertEquals(false, m.at(120f, 100f))
        assertEquals(true, m.grown(2).at(116f, 116f))
        assertEquals(false, m.grown(2).at(130f, 100f))
        assertEquals(false, m.grown(1).at(-5f, 900f))
        val edge = TrafficPicture(9).apply { put(intArrayOf(green), 8, 8, 1) }.mask()
        assertTrue(edge.at(8f, 8f))
        assertTrue(!edge.at(0f, 8f))
    }

    @Test fun `a road Google shows nothing for stays empty`() {
        assertTrue(match(Paint(), road(2, false, 0f, 50f, 256f, 50f)).isEmpty())
    }

    @Test fun `streets that go on into each other are joined, one-way ones only head to tail`() {
        val two = TrafficLines.join(listOf(road(3, false, 0f, 0f, 50f, 0f), road(3, false, 100f, 0f, 50f, 0f), road(3, false, 100f, 0f, 150f, 0f)))
        assertEquals(1, two.size)
        assertArrayEquals(floatArrayOf(0f, 50f, 100f, 150f), two[0].x.sortedArray(), 0f)
        assertEquals(4, two[0].x.size)
        val on = TrafficLines.join(listOf(road(3, true, 50f, 0f, 100f, 0f), road(3, true, 0f, 0f, 50f, 0f)))
        assertArrayEquals(floatArrayOf(0f, 50f, 100f), on.single().x, 0f)
        assertEquals(2, TrafficLines.join(listOf(road(3, true, 0f, 0f, 50f, 0f), road(3, true, 100f, 0f, 50f, 0f))).size)
        // Three at one place is a junction, and another kind of road is another road.
        assertEquals(3, TrafficLines.join(listOf(road(3, false, 0f, 0f, 50f, 0f), road(3, false, 50f, 0f, 90f, 0f), road(3, false, 50f, 0f, 50f, 40f))).size)
        assertEquals(2, TrafficLines.join(listOf(road(3, false, 0f, 0f, 50f, 0f), road(4, false, 50f, 0f, 90f, 0f))).size)
    }

    @Test fun `a written tile reads back`() {
        val piece = TrafficLines.Piece(TrafficPicture.HEAVY, 2, -1, true, floatArrayOf(-4f, 10f, 10.01f), floatArrayOf(0f, 20f, 20f))
        val next = TrafficLines.Piece(TrafficPicture.FREE, 4, 1, false, floatArrayOf(0f, 2f), floatArrayOf(0f, 3f))
        val w = TrafficLines.write(listOf(piece, next), 256)
        TrafficIncidents.write(listOf(TrafficIncidents.Incident(TrafficIncidents.WORKS, 0.5, 0.25)), 2, 2, 1, w)
        val lines = MvtLines.decodeRaw(w.bytes(), TrafficLines.LAYER)
        assertEquals(2, lines.size)
        assertArrayEquals(intArrayOf(-64, 0, 160, 320), lines[0].xy)
        assertArrayEquals(intArrayOf(0, 0, 32, 48), lines[1].xy)
        assertEquals("1", lines[1].props["level"])
        assertEquals(MvtWriter.EXTENT, lines[0].extent)
        assertEquals(mapOf("level" to "3", "rank" to "2", "side" to "-1", "one" to "1", "new" to "0"), lines[0].props)
        assertEquals(0, MvtLines.decodeRaw(w.bytes(), TrafficIncidents.LAYER).size) // a point is no line
    }

    @Test fun `incidents are read from Google's list`() {
        fun one(x: Long, y: Long, type: Int, caption: String) = "{id:\"0\",a:[0,0,$x,$y,$x,$y],bb:[-9,-15,8,2],c:\"{40154408:{feature:{appearance:[22]}}," +
            "43538507:{incident_id:\\\"1\\\",caption_text:\\\"$caption\\\",incident_type:$type,is_user_moderation_enabled:true}}\",io:[0,-6]}"
        val reply = "[{id:\"tuw\",base:[1,2],zrange:[12,12],layer:\"\",features:[" +
            listOf(one(1L shl 30, 1L shl 29, 1, "Road closed"), one(5, 6, 3, "Construction zone"), one(7, 8, 9, "Crash"), one(9, 9, 12, "Object on road")).joinToString(",") + "]}]"
        val got = TrafficIncidents.parse(reply)
        assertEquals(listOf(TrafficIncidents.CLOSED, TrafficIncidents.WORKS, TrafficIncidents.CRASH, TrafficIncidents.OTHER), got.map { it.kind })
        assertEquals(TrafficIncidents.Incident(TrafficIncidents.CLOSED, 0.5, 0.25), got[0])
        assertTrue(TrafficIncidents.parse("[{id:\"tuw\",zrange:[15,15],layer:\"\"}]").isEmpty())
        assertTrue(TrafficIncidents.parse("<html>").isEmpty())
    }
}
