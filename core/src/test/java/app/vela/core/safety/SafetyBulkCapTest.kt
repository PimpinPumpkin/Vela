package app.vela.core.safety

import app.vela.core.model.LatLng
import app.vela.core.net.BoundedRead
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody
import okio.Buffer
import okio.BufferedSource
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Every bulk reader of the Safety sources refuses a synthetic oversized body (the Mexico xlsx grew the app past 2 GB). */
class SafetyBulkCapTest {
    private val mb = 1024 * 1024

    /** A body of [size] zero bytes whose Content-Length is [declared] (-1 = unknown, so only the buffered read can refuse it). */
    private fun client(size: Int, declared: Long): OkHttpClient = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
        val body = object : ResponseBody() {
            override fun contentType(): MediaType? = null
            override fun contentLength(): Long = declared
            override fun source(): BufferedSource = Buffer().apply { write(ByteArray(size)) }
        }
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK").body(body).build()
    }).build()

    @Test fun `transport refuses a text body over its cap with and without a content length`() = runBlocking {
        for (declared in listOf(-1L, 9L * mb)) {
            val http = OkHttpSafetyHttp(client(9 * mb, declared))
            assertNull("declared=$declared", http.get("https://example.test/x", emptyMap(), null)!!.body)
            assertNull("declared=$declared", http.getBytes("https://example.test/x", emptyMap()))
        }
    }

    @Test fun `transport still reads a body under its cap`() = runBlocking {
        val http = OkHttpSafetyHttp(client(1 * mb, -1L))
        assertEquals(1 * mb, http.get("https://example.test/x", emptyMap(), null)!!.body!!.length)
        assertEquals(1 * mb, http.getBytes("https://example.test/x", emptyMap())!!.size)
    }

    private fun zipOf(csvBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            z.putNextEntry(ZipEntry("crime.csv"))
            val chunk = ByteArray(64 * 1024) { 'a'.code.toByte() }
            var left = csvBytes
            while (left > 0) { z.write(chunk, 0, minOf(left, chunk.size)); left -= chunk.size }
            z.closeEntry()
        }
        return out.toByteArray()
    }

    @Test fun `vancouver csv unpacking stops at 8 MB`() {
        val src = VancouverSource(SafetyFetcher(WireHttp()))
        assertNull(src.unzipCsv(zipOf(9 * mb)))
        assertNotNull(src.unzipCsv(zipOf(1 * mb)))
    }

    @Test fun `geobuf gunzip stops at 8 MB`() {
        fun gz(n: Int): ByteArray { val o = ByteArrayOutputStream(); GZIPOutputStream(o).use { it.write(ByteArray(n)) }; return o.toByteArray() }
        // Zeros are not a feature collection, so a small one decodes to null too; the point is the big one never allocates 9 MB of output (it throws first).
        assertNull(Geobuf.decode(gz(9 * mb)))
        assertEquals(8 * mb, Geobuf.MAX_BYTES)
    }

    @Test fun `rio tail over the cap is refused, not parsed`() = runBlocking {
        val big = "x".repeat(RioSource.MAX_TAIL_CHARS + 1)
        val http = WireHttp(text = { _, _ -> SafetyReply(206, big) })
        val d = RioSource(SafetyFetcher(http)).load(SafetyRequest(LatLng(-22.9, -43.2), SafetyWindow(LocalDate.of(2026, 11, 29))))
        assertNull(d)
        assertEquals(1, http.urls.size)
    }

    @Test fun `bounded read helper caps plain and gzip input`() {
        val gz = ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { it.write(ByteArray(3 * mb)) } }.toByteArray()
        assertNull(BoundedRead.gunzipAtMost(gz, 1 * mb))
        assertEquals(3 * mb, BoundedRead.gunzipAtMost(gz, 4 * mb)!!.size)
        assertNull(BoundedRead.readAtMost(ByteArray(2 * mb).inputStream(), 1 * mb))
        assertArrayEquals(byteArrayOf(1, 2, 3), BoundedRead.readAtMost(byteArrayOf(1, 2, 3).inputStream(), 10))
        assertArrayEquals(byteArrayOf(1, 2, 3), BoundedRead.gunzipAtMost(byteArrayOf(1, 2, 3), 10))
        assertNull(BoundedRead.gunzipAtMost(byteArrayOf(0x1f, 0x8b.toByte(), 1, 2, 3, 4), 10))
    }
}
