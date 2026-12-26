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
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * The "updated <date>" on an installed region's row (SPEC 7.3): the newest bake among its routing
 * file, place pack, places and basemap archives, and it moves when any of them is updated, whole or
 * by a patch. Routing files are rebaked every 90 days and a pack's rev is a counter, so a date read
 * from those two alone stayed put through an Update that brought new places or a new map.
 */
class RegionBakeDateTest {
    private val dir: File = Files.createTempDirectory("bakedate").toFile()
    private val context = object : ContextWrapper(null) {
        override fun getFilesDir(): File = dir
    }

    private fun resource(name: String): ByteArray = RegionBakeDateTest::class.java.getResourceAsStream(name)!!.use { it.readBytes() }

    private val plainArchive = ByteArray(4096).also { "PMTiles".toByteArray().copyInto(it) }

    /** A pack zip holding one `.db` that starts with SQLite's magic. */
    private val packZip: ByteArray = ByteArrayOutputStream().also { bytes ->
        ZipOutputStream(bytes).use { z ->
            z.putNextEntry(ZipEntry("pack.db"))
            z.write(ByteArray(64).also { "SQLite format 3\u0000".toByteArray().copyInto(it) })
            z.closeEntry()
        }
    }.toByteArray()

    // Serves the real patch fixture pair for the patch path, a pack zip, and a bare archive otherwise.
    private val http = OkHttpClient.Builder()
        .addInterceptor(Interceptor { chain ->
            val url = chain.request().url.toString()
            val body = when {
                url.endsWith(".vpatch") -> resource("/chain.vpatch")
                url.endsWith("/patched.pmtiles") -> resource("/patched.pmtiles")
                url.endsWith(".zip") -> packZip
                else -> plainArchive
            }
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(body.toResponseBody("application/octet-stream".toMediaType())).build()
        })
        .build()

    private val obf = ObfStore(context, http)
    private val packs = PoiPackStore(context, http)
    private val places = PlacesTileStore(context, http)
    private val basemap = BasemapTileStore(context, http)

    private val delaware = RoutingRegion("delaware", "Delaware (state)", "https://x/delaware.obf", 8, 38.45, -75.79, 40.03, -74.96)

    private fun archive(id: String, rev: Int, url: String = "https://x/$id.pmtiles", box: DoubleArray = doubleArrayOf(38.45, -75.79, 40.03, -74.96), delta: PmtilesRegionStore.Delta? = null) =
        PmtilesRegionStore.Region(id, id, url, 1.0, box[0], box[1], box[2], box[3], rev, delta)

    private fun pack(rev: Int, updatedAt: String) =
        delaware.copy(url = "https://x/delaware.zip", rev = rev, updatedAt = updatedAt)

    private fun date(skip: Set<String> = emptySet()) =
        RegionBakeDate.of(delaware, obf, packs, "delaware".takeIf { it in packs.installedIds() }, listOf(places, basemap), skip)

    @After fun cleanup() { dir.deleteRecursively() }

    @Test fun `a whole places download moves the date past the routing file's`() = runBlocking {
        obf.writeRev("delaware", 20261001)
        assertEquals(20261001, date())
        assertTrue(places.download(archive("delaware", 20261203)) { })
        assertTrue(basemap.download(archive("delaware", 20261127)) { })
        assertEquals(20261203, date())
        // The row's Update downloads the newer bake whole over the installed copy.
        assertTrue(places.download(archive("delaware", 20261210), replace = true) { })
        assertEquals(20261210, date())
    }

    @Test fun `a whole basemap download moves the date too`() = runBlocking {
        obf.writeRev("delaware", 20261001)
        assertTrue(basemap.download(archive("delaware", 20261028)) { })
        assertEquals(20261028, date())
        assertTrue(basemap.download(archive("delaware", 20261127), replace = true) { })
        assertEquals(20261127, date())
    }

    @Test fun `a patched archive moves the date to the patch's revision`() = runBlocking {
        obf.writeRev("delaware", 20261001)
        assertTrue(places.download(archive("delaware", 20261210, url = "https://x/patched.pmtiles")) { })
        assertEquals(20261210, date())
        val next = archive("delaware", 20261211, delta = PmtilesRegionStore.Delta(20261210, "https://x/places-delaware.20261210.vpatch", 0.01))
        val notes = ArrayList<String>()
        assertTrue("the patch must apply: $notes", places.updateWithDelta(next, onProgress = { }, log = { notes += it }))
        assertTrue(notes.any { "patched 20261210 -> 20261211" in it })
        assertEquals(20261211, date())
    }

    @Test fun `a refused patch leaves the date where it was`() = runBlocking {
        obf.writeRev("delaware", 20261001)
        assertTrue(places.download(archive("delaware", 20261203)) { })
        // A patch from a revision other than the installed one is refused before anything is read.
        val next = archive("delaware", 20261211, delta = PmtilesRegionStore.Delta(20261210, "https://x/places-delaware.20261210.vpatch", 0.01))
        assertTrue(!places.updateWithDelta(next, onProgress = { }))
        assertEquals(20261203, date())
    }

    @Test fun `a place pack counts by its bake date, never by its rev`() = runBlocking {
        obf.writeRev("delaware", 20261001)
        assertTrue(packs.download(pack(6, "2026-12-02T07:45:32Z")) { })
        assertEquals(6, packs.installedRev("delaware"))
        assertEquals(20261202, date())
        assertTrue(packs.download(pack(7, "2026-12-30T07:45:32Z")) { })
        assertEquals(20261230, date())
    }

    @Test fun `a pack installed before dates were kept takes its manifest row's date`() = runBlocking {
        obf.writeRev("delaware", 20261001)
        assertTrue(packs.download(pack(6, "")) { })
        assertEquals(20261001, date())
        // A newer row is another bake: its date is not the installed pack's.
        packs.backfillDates(listOf(pack(7, "2026-12-30T07:45:32Z")))
        assertEquals(20261001, date())
        packs.backfillDates(listOf(pack(6, "2026-12-02T07:45:32Z")))
        assertEquals(20261202, date())
        packs.delete("delaware")
        assertEquals(0, packs.installedDate("delaware"))
    }

    @Test fun `only the region's own archives count`() = runBlocking {
        obf.writeRev("delaware", 20261001)
        // Kentucky's archive, a grid cell inside Delaware, and the world basemap are not Delaware's.
        assertTrue(places.download(archive("kentucky", 20261212, box = doubleArrayOf(36.5, -89.6, 39.2, -81.9))) { })
        assertTrue(places.installFile("delaware.n39.0w075.5", File(dir, "slice.tmp").apply { writeBytes(plainArchive) }, doubleArrayOf(39.0, -75.5, 39.5, -75.0), 20261211))
        assertTrue(basemap.download(archive(BasemapTileStore.WORLD_ID, 20261213, box = doubleArrayOf(-85.0, -180.0, 85.0, 180.0))) { })
        assertEquals(20261001, date(skip = setOf("delaware.n39.0w075.5")))
        // An archive of another id whose box center is inside the region does count.
        assertTrue(places.download(archive("delaware-north", 20261205, box = doubleArrayOf(39.4, -75.8, 39.85, -75.4))) { })
        assertEquals(20261205, date(skip = setOf("delaware.n39.0w075.5")))
    }

    @Test fun `only yyyymmdd values are dates`() {
        assertEquals(0, RegionBakeDate.date(0))
        assertEquals(0, RegionBakeDate.date(6))
        assertEquals(20261001, RegionBakeDate.date(20261001))
        assertEquals(20261202, RegionBakeDate.fromIso("2026-12-02T07:45:32Z"))
        assertEquals(20261202, RegionBakeDate.fromIso("2026-12-02"))
        assertEquals(0, RegionBakeDate.fromIso(""))
        assertEquals(0, RegionBakeDate.fromIso(null))
        assertEquals(0, RegionBakeDate.fromIso("2026-13-02T00:00:00Z"))
        assertEquals(0, RegionBakeDate.fromIso("yesterday"))
    }
}
