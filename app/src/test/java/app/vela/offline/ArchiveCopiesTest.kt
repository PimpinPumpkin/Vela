package app.vela.offline

import android.content.ContextWrapper
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * An archive replaced on disk goes under a new name (SPEC 7.3, Archive patches): MapLibre keeps an
 * archive's header and directories in memory by its path, and a new file at the old path failed
 * every tile it had not drawn yet until the app restarted.
 */
class ArchiveCopiesTest {
    private val dir: File = Files.createTempDirectory("archives").toFile()
    private val context = object : ContextWrapper(null) {
        override fun getFilesDir(): File = dir
    }
    private val body = ByteArray(4096).also { "PMTiles".toByteArray().copyInto(it) }
    private val http = OkHttpClient.Builder()
        .addInterceptor(Interceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(body.toResponseBody("application/octet-stream".toMediaType())).build()
        })
        .build()
    private val store = PlacesTileStore(context, http)
    private fun region(id: String, rev: Int) =
        PmtilesRegionStore.Region(id, id, "https://x/$id.pmtiles", 1.0, 38.0, -78.0, 39.0, -77.0, rev)
    private fun names() = File(dir, "places").list().orEmpty().filter { it.endsWith(".pmtiles") }.sorted()

    @After fun cleanup() { dir.deleteRecursively() }

    @Test
    fun `a first download keeps the plain name, a replacement takes the next one`() = runBlocking {
        assertTrue(store.download(region("dc", 1)) { })
        assertEquals("dc.pmtiles", store.installed()["dc"]?.name)
        assertTrue(store.download(region("dc", 2), replace = true) { })
        assertEquals("dc@1.pmtiles", store.installed()["dc"]?.name)
        assertEquals(listOf("dc@1.pmtiles"), names())
        assertEquals(2, store.installedRev("dc"))
        assertTrue(store.download(region("dc", 3), replace = true) { })
        assertEquals(listOf("dc@2.pmtiles"), names())
    }

    @Test
    fun `a cell slice installed again takes a new name, dots in its id kept`() = runBlocking {
        val id = "district-of-columbia.n38.5w077.0"
        fun slice() = File(dir, "slice.tmp").apply { writeBytes(body) }
        assertTrue(store.installFile(id, slice(), doubleArrayOf(38.0, -78.0, 39.0, -77.0), 1))
        assertTrue(store.installFile(id, slice(), doubleArrayOf(38.0, -78.0, 39.0, -77.0), 2))
        assertEquals(setOf(id), store.installedIds())
        assertEquals("$id@1.pmtiles", store.installed()[id]?.name)
        store.delete(id)
        assertTrue(store.installedIds().isEmpty())
        assertTrue(names().isEmpty())
    }

    @Test
    fun `of two copies left by a cut update the newer counts`() {
        File(dir, "places").mkdirs()
        File(dir, "places/ky.pmtiles").writeBytes(body)
        File(dir, "places/ky@3.pmtiles").writeBytes(body)
        assertEquals("ky@3.pmtiles", store.installed()["ky"]?.name)
        assertEquals("ky", PmtilesRegionStore.idOf(File("ky@3.pmtiles")))
        assertNull(store.installed()["ky@3"])
        assertFalse(store.installedIds().contains("ky@3"))
    }
}
