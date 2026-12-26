package app.vela.core.gtiles

import app.vela.core.gtiles.TileWriter.Companion.box
import java.util.Base64
import kotlin.random.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** [GTileDecoder] and [GTileRequest] against tiles the test writes itself ([TileWriter]): two squares over Davis. */
class GTileDecoderTest {
    private val near = TileWriter(17, 21208, 50309, extent = 4096)
        .full(0, 543)
        .area(0, 3060, rings = listOf(box(100, 100, 900, 900), box(300, 300, 500, 500, hole = true), box(2000, 100, 2400, 400)), style = 7)
        .mesh(0, 557, field = 8, points = intArrayOf(0, 0, 800, 0, 800, 600))
        .mesh(0, 557, field = 10, points = intArrayOf(0, 1000, 0, 1200, 400, 1000, 400, 1200, 900, 1000))
        .line(0, 557, 12, style = 3, paths = listOf(intArrayOf(-40, 10, 50, 60, 4200, 80), intArrayOf(5, 5, 9, 9)))
        .name(2185, 3111, 3118, at = intArrayOf(700, 1500), first = listOf("" to 40), second = listOf("Example" to 9, "Coffee" to 9), rank = 12, style = 7300, id = "0x1:0x2", plain = "Example Coffee")
        .name(2185, 3060, at = intArrayOf(9, 8), hidden = "Quiet Park")
        .name(1700, path = intArrayOf(0, 0, 100, 0, 200, 50), first = listOf("F St" to 2))
    private val far = TileWriter(13, 1325, 3144, extent = 1024).full(0, 543)

    @Test fun `a reply is cut into its tiles, whatever its mask byte is`() {
        for (mask in listOf(0x9b, 0x00, 0x42, 0xff)) {
            val parts = GTileDecoder.split(TileWriter.reply(listOf(near, far), mask))
            assertEquals("mask $mask", listOf(GTileKey(17, 21208, 50309), GTileKey(13, 1325, 3144)), parts.map { it.key })
            assertArrayEquals(near.payload(), parts[0].payload)
        }
    }

    @Test fun `rings, holes, fans, strips and whole tiles`() {
        val t = near.tile()
        assertEquals(4096, t.extent)
        assertTrue(t.areas[0].full)
        assertArrayEquals(intArrayOf(0, 0, 4096, 0, 4096, 4096, 0, 4096), t.areas[0].polygons.single().single())
        val park = t.areas[1]
        assertArrayEquals(intArrayOf(0, 3060), park.type); assertEquals(7, park.style)
        assertEquals("two parks, one with a hole", listOf(2, 1), park.polygons.map { it.size })
        assertArrayEquals(box(300, 300, 500, 500, hole = true), park.polygons[0][1])
        assertArrayEquals(intArrayOf(0, 0, 800, 0, 800, 600), t.areas[2].polygons.single().single())
        // A strip runs up one side and down the other; its outline goes once round.
        assertArrayEquals(intArrayOf(0, 1000, 400, 1000, 900, 1000, 400, 1200, 0, 1200), t.areas[3].polygons.single().single())
    }

    @Test fun `lines keep their paths, also past the border`() {
        val l = near.tile().lines.single()
        assertArrayEquals(intArrayOf(0, 557, 12), l.type); assertEquals(3, l.style)
        assertEquals(2, l.paths.size)
        assertArrayEquals(intArrayOf(-40, 10, 50, 60, 4200, 80), l.paths[0])
    }

    @Test fun `names with icon, place, path and hidden text`() {
        val (cafe, park, street) = near.tile().names
        assertEquals(listOf("Example", "Coffee"), cafe.lines)
        assertEquals("", cafe.main.single().text); assertEquals(40, cafe.main.single().style)
        assertEquals("0x1:0x2", cafe.placeId); assertEquals("Example Coffee", cafe.plain)
        assertEquals(12, cafe.rank); assertEquals(7300, cafe.style)
        assertArrayEquals(intArrayOf(700, 1500), cafe.at)
        assertEquals("Quiet Park", park.hidden); assertTrue(park.lines.isEmpty())
        assertNull(street.at); assertArrayEquals(intArrayOf(0, 0, 100, 0, 200, 50), street.path)
    }

    @Test fun `damaged data never throws`() {
        assertTrue(GTileDecoder.split(ByteArray(0)).isEmpty())
        assertTrue(GTileDecoder.split("<!doctype html><title>Sorry</title>".toByteArray()).isEmpty())
        assertNull(GTileDecoder.decode(ByteArray(0)))
        val good = near.payload(); val reply = TileWriter.reply(listOf(near, far))
        for (n in 0 until good.size step 7) GTileDecoder.decode(good.copyOf(n))
        val r = Random(4)
        repeat(3000) {
            GTileDecoder.decode(good.copyOf().also { b -> repeat(3) { b[r.nextInt(b.size)] = r.nextInt().toByte() } })
            if (it % 10 == 0) GTileDecoder.split(reply.copyOf().also { b -> b[r.nextInt(b.size)] = r.nextInt().toByte() })
        }
        // A place outside the grid, and a grid size nobody has seen.
        assertNull(GTileDecoder.decode(Bytes().msg(1) { int(1, 3); int(2, 8); int(3, 0) }.msg(2) { int(2, 2) }.done()))
        assertNull(GTileDecoder.decode(Bytes().msg(1) { int(1, 3); int(2, 0); int(3, 0) }.msg(2) { int(2, 9) }.done()))
    }

    @Test fun `one damaged shape leaves only itself out`() {
        val bytes = Bytes().msg(1) { int(1, 3); int(2, 1); int(3, 2) }.msg(2) { int(2, 2) }.msg(8) {
            msg(3) { packed(1, listOf(0, 543)) }
            msg(1) { int(17, 0); msg(1) { bytes(1, byteArrayOf(-1)) } } // a number without its end
            msg(1) { int(17, 0); msg(1) { points(1, box(1, 1, 5, 5)) } }
        }.done()
        assertEquals(1, checkNotNull(GTileDecoder.decode(bytes)).areas.size)
    }

    @Test fun `one address asks for many tiles, in a language`() {
        val u = GTileRequest.url(listOf(GTileKey(17, 21208, 50309), GTileKey(13, 1325, 3144)), "fr", "ca", format = 900)
        assertTrue(u, u.startsWith("https://www.google.com/maps/vt/proto?bpb=") && u.endsWith("&authuser=0"))
        val sent = Base64.getUrlDecoder().decode(u.substringAfter("bpb=").substringBefore('&'))
        fun has(b: ByteArray) = (0..sent.size - b.size).any { i -> b.indices.all { sent[i + it] == b[it] } }
        assertTrue(has(Bytes().int(1, 17).int(2, 21208).int(3, 50309).done())); assertTrue(has(Bytes().int(1, 13).int(2, 1325).int(3, 3144).done()))
        assertTrue(has(Bytes().text(2, "fr").text(3, "ca").done()))
        assertTrue("the format number", has(Bytes().int(28, 900).done()))
        val most = GTileRequest.url((0 until GTileRequest.MAX_TILES).map { GTileKey(19, 84000 + it, 201000) }, "en", "us")
        assertTrue("a full request stays under 8 KB: ${most.length}", most.length < 8000)
        assertEquals("https://www.google.com/x?q=", GTileRequest.url(emptyList(), "en", "us", template = "https://www.google.com/x?q={BPB}").take(27))
    }

    @Test fun `today's format number is read off the Maps page and only grows`() {
        assertEquals(812, GTileRequest.formatIn("""x,["/maps/vt"],812,null"""))
        assertNull(GTileRequest.formatIn("<html>no map here</html>"))
        val old = GTileRequest.format
        val told = ArrayList<Int>()
        GTileRequest.onLearned = { told += it }
        try {
            assertTrue(GTileRequest.learn("""["/maps/vt"],${old + 3},"""))
            assertFalse("the same number again", GTileRequest.learn("""["/maps/vt"],${old + 3},"""))
            assertFalse(GTileRequest.learn("nothing"))
            GTileRequest.restore(old)
            assertEquals(old + 3, GTileRequest.format)
            assertEquals(listOf(old + 3), told)
        } finally { GTileRequest.onLearned = null }
        assertNotNull(GTileRequest.url(emptyList(), "en", "us"))
    }
}
