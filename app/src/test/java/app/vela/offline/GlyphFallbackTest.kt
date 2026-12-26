package app.vela.offline

import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class GlyphFallbackTest {
    private val base = "https://fonts.example.test/Vela/fonts"
    private val italic = "$base/Noto%20Sans%20Italic/0-255.pbf"

    @Test fun `a request to the font host parses to stack and range`() {
        assertEquals("Noto Sans Italic" to "0-255", GlyphFallback.parse(italic, base))
        assertEquals("Noto Sans Bold" to "8192-8447", GlyphFallback.parse("$base/Noto%20Sans%20Bold/8192-8447.pbf", "$base/"))
    }

    @Test fun `other hosts and other files are left alone`() {
        assertNull(GlyphFallback.parse("https://tiles.openfreemap.org/fonts/Noto%20Sans%20Italic/0-255.pbf", base))
        assertNull(GlyphFallback.parse("$base/Noto%20Sans%20Italic/readme.txt", base))
        assertNull(GlyphFallback.parse("https://tiles.openfreemap.org/planet/x/1/2/3.pbf", base))
    }

    private fun client(bundled: Map<String, ByteArray>, net: (Request) -> Response): Pair<OkHttpClient, MutableList<String>> {
        val seen = mutableListOf<String>()
        val c = OkHttpClient.Builder()
            .addInterceptor(GlyphFallback({ base }) { s, r -> bundled["$s/$r"] })
            .addInterceptor(Interceptor { chain -> seen += chain.request().url.toString(); net(chain.request()) })
            .build()
        return c to seen
    }

    private fun ok(req: Request, body: ByteArray) = Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
        .body(body.toResponseBody("application/x-protobuf".toMediaType())).build()

    @Test fun `a working host is served as is`() {
        val (c, seen) = client(mapOf("Noto Sans Italic/0-255" to byteArrayOf(9))) { ok(it, byteArrayOf(1, 2)) }
        val r = c.newCall(Request.Builder().url(italic).build()).execute()
        assertArrayEquals(byteArrayOf(1, 2), r.body!!.bytes())
        assertEquals(listOf(italic), seen)
    }

    @Test fun `an unresolvable host falls back to the bundled range`() {
        val (c, seen) = client(mapOf("Noto Sans Italic/0-255" to byteArrayOf(9))) { throw java.net.UnknownHostException("no dns") }
        val r = c.newCall(Request.Builder().url(italic).build()).execute()
        assertEquals(200, r.code)
        assertArrayEquals(byteArrayOf(9), r.body!!.bytes())
        assertEquals(listOf(italic), seen)
    }

    @Test fun `an http error also falls back`() {
        val (c, _) = client(mapOf("Noto Sans Italic/0-255" to byteArrayOf(9))) {
            Response.Builder().request(it).protocol(Protocol.HTTP_1_1).code(404).message("no").body(ByteArray(0).toResponseBody(null)).build()
        }
        assertArrayEquals(byteArrayOf(9), c.newCall(Request.Builder().url(italic).build()).execute().body!!.bytes())
    }

    @Test fun `a range that is not bundled goes to OpenFreeMap's Noto host`() {
        val far = "$base/Noto%20Sans%20Italic/12288-12543.pbf"
        val (c, seen) = client(emptyMap()) { if (it.url.host == "tiles.openfreemap.org") ok(it, byteArrayOf(7)) else throw IOException("down") }
        val r = c.newCall(Request.Builder().url(far).build()).execute()
        assertArrayEquals(byteArrayOf(7), r.body!!.bytes())
        assertEquals(listOf(far, "https://tiles.openfreemap.org/fonts/Noto%20Sans%20Italic/12288-12543.pbf"), seen)
    }

    @Test fun `when every source fails the original error surfaces`() {
        val (c, _) = client(emptyMap()) { throw java.net.UnknownHostException("no dns") }
        val e = runCatching { c.newCall(Request.Builder().url("$base/Noto%20Sans%20Bold/12288-12543.pbf").build()).execute() }.exceptionOrNull()
        assertTrue(e is java.net.UnknownHostException)
    }

    @Test fun `regular is the app's own face for its ranges and the host's for the rest`() {
        val (c, seen) = client(mapOf("Noto Sans Regular/0-255" to byteArrayOf(5))) { ok(it, byteArrayOf(8)) }
        assertArrayEquals(byteArrayOf(5), c.newCall(Request.Builder().url("$base/Noto%20Sans%20Regular/0-255.pbf").build()).execute().body!!.bytes())
        assertEquals(emptyList<String>(), seen)
        assertArrayEquals(byteArrayOf(8), c.newCall(Request.Builder().url("$base/Noto%20Sans%20Regular/19968-20223.pbf").build()).execute().body!!.bytes())
        assertEquals(listOf("$base/Noto%20Sans%20Regular/19968-20223.pbf"), seen)
    }

    @Test fun `an offline pack without a medium stack gets one with every range regular has`() {
        val root = java.nio.file.Files.createTempDirectory("glyphs").toFile()
        try {
            val regular = java.io.File(root, "Noto Sans Regular").apply { mkdirs() }
            for (r in listOf("0-255", "19968-20223")) java.io.File(regular, "$r.pbf").writeBytes(byteArrayOf(1))
            GlyphFallback.overlay(root) { stack, range -> if (range == "0-255") byteArrayOf(if (stack.endsWith("Medium")) 3 else 2) else null }
            fun bytes(p: String) = java.io.File(root, p).readBytes()
            assertArrayEquals(byteArrayOf(2), bytes("Noto Sans Regular/0-255.pbf"))
            assertArrayEquals(byteArrayOf(3), bytes("Noto Sans Medium/0-255.pbf"))
            assertArrayEquals(byteArrayOf(1), bytes("Noto Sans Medium/19968-20223.pbf"))
        } finally { root.deleteRecursively() }
    }

    @Test fun `medium stack serves bundled ranges locally and falls back to regular for non-latin ranges`() {
        val medLatin = "$base/Noto%20Sans%20Medium/0-255.pbf"
        val medCjk = "$base/Noto%20Sans%20Medium/19968-20223.pbf"
        val (c, seen) = client(mapOf("Noto Sans Medium/0-255" to byteArrayOf(4, 2))) { ok(it, byteArrayOf(8, 8)) }
        // Bundled Latin range is served immediately without hitting the network.
        assertArrayEquals(byteArrayOf(4, 2), c.newCall(Request.Builder().url(medLatin).build()).execute().body!!.bytes())
        assertEquals(emptyList<String>(), seen)
        // Non-bundled CJK range transparently rewrites to Noto Sans Regular so CJK labels stay visible.
        assertArrayEquals(byteArrayOf(8, 8), c.newCall(Request.Builder().url(medCjk).build()).execute().body!!.bytes())
        assertEquals(listOf("$base/Noto%20Sans%20Regular/19968-20223.pbf"), seen)
    }

    @Test fun `every range the app answers for is bundled for both faces`() {
        for (stack in GlyphFallback.LOCAL_FIRST_STACKS) for (range in GlyphFallback.BUNDLED_RANGES) {
            val f = java.io.File("src/main/assets/glyphs/$stack/$range.pbf")
            assertTrue("$f", f.length() > 10_000)
            assertTrue("$f names its stack", String(f.readBytes().copyOf(40), Charsets.ISO_8859_1).contains(stack))
        }
    }
}
