package app.vela.ui

import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** A schedule over the size cap: the ranged read and the forward stream keep only routes and trips, against a local server (with and without Range). */
class LiveVehicleLightIndexTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var server: HttpServer
    private var served = 0L
    private lateinit var zip: ByteArray

    @Before fun start() {
        val b = ByteArrayOutputStream()
        ZipOutputStream(b).use { z ->
            z.putNextEntry(ZipEntry("agency.txt")); z.write("agency_id\nA\n".toByteArray()); z.closeEntry()
            z.putNextEntry(ZipEntry("stop_times.txt"))
            val rnd = java.util.Random(7)
            repeat(40_000) { z.write("t$it,${rnd.nextInt(1_000_000)},08:00:00,s${rnd.nextInt(5000)},$it\n".toByteArray()) }
            z.closeEntry()
            z.putNextEntry(ZipEntry("gtfs/routes.txt"))
            z.write("route_id,route_short_name,route_long_name,route_type\n   r1,12,Main,3\nr2,,Harbour Line,0\nr3,xr2341000,Elizabeth line,2\n".toByteArray()); z.closeEntry()
            z.putNextEntry(ZipEntry("trips.txt"))
            z.write("route_id,service_id,trip_id,trip_headsign\nr1,s,t1,Downtown\n r2 ,s, t2 ,Pier\nr3,s,t3,East\nrX,s,t4,Nowhere\n".toByteArray()); z.closeEntry()
        }
        zip = b.toByteArray()
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/r.zip") { ex ->
            val range = ex.requestHeaders.getFirst("Range")
            val total = zip.size
            var from = 0; var to = total - 1
            if (range != null) {
                val m = Regex("bytes=([0-9]*)-([0-9]*)").matchEntire(range)!!
                if (m.groupValues[1].isEmpty()) from = maxOf(0, total - m.groupValues[2].toInt()) else { from = m.groupValues[1].toInt(); if (m.groupValues[2].isNotEmpty()) to = minOf(total - 1, m.groupValues[2].toInt()) }
                ex.responseHeaders.add("Content-Range", "bytes $from-$to/$total")
            }
            val body = zip.copyOfRange(from, to + 1)
            ex.sendResponseHeaders(if (range != null) 206 else 200, body.size.toLong()); ex.responseBody.use { it.write(body) }
            served += body.size
        }
        server.createContext("/n.zip") { ex -> // ignores Range
            ex.sendResponseHeaders(200, zip.size.toLong()); ex.responseBody.use { it.write(zip) }
            served += zip.size
        }
        server.start()
    }

    @After fun stop() { server.stop(0) }

    private fun url(p: String) = "http://127.0.0.1:${server.address.port}/$p"
    private fun feed() = LiveVehicles.Feed("light", 0.0, 0.0, 1.0, 1.0, "", "")

    private fun check(out: java.io.File) {
        val rows = out.readLines().map { it.split('\t') }
        assertEquals(3, rows.size) // t4's route is unknown: not indexed
        val byTrip = rows.associateBy { it[0] }
        assertEquals("12", byTrip["t1"]!![1])
        assertEquals("Harbour Line", byTrip["t2"]!![1]) // no short name: the long name stands, as the routes file reads it
        assertEquals("Elizabeth", byTrip["t3"]!![1]) // a short name that is an identifier gives way to the long name, shortened
        assertEquals("r1", byTrip["t1"]!![5]); assertEquals("Pier", byTrip["t2"]!![3])
        assertTrue(java.io.File(out.parentFile, "light-routes.tsv").readLines().size == 3)
    }

    @Test fun rangedReadFetchesOnlyRoutesAndTrips() {
        val out = tmp.newFile("light.tsv")
        served = 0
        VehicleSchedule.buildIndexRanged(feed(), out, 10_000_000L, url("r.zip"))
        check(out)
        assertTrue("fetched $served of ${zip.size}", served < zip.size / 4)
    }

    @Test fun serverWithoutRangeIsRefusedAndTheStreamReadsForward() {
        val out = tmp.newFile("light.tsv")
        try { VehicleSchedule.buildIndexRanged(feed(), out, 10_000_000L, url("n.zip")); fail() } catch (_: VehicleSchedule.NoRanges) {}
        VehicleSchedule.buildIndexStreamed(feed(), out, url("n.zip"))
        check(out)
    }

    @Test fun rangedReadRespectsTheDownloadCap() {
        val out = tmp.newFile("light.tsv")
        try { VehicleSchedule.buildIndexRanged(feed(), out, 20L, url("r.zip")); fail() } catch (_: VehicleSchedule.ZipTooBig) {}
        assertFalse(java.io.File(out.parentFile, "light-routes.tsv").exists())
    }
}
