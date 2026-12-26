package app.vela.core.feed

import app.vela.core.data.ParkingKind
import app.vela.core.data.ParkingLot
import app.vela.core.model.LatLng
import app.vela.core.model.Place
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.Instant

/** The open feeds on recorded replies of 2026-12-22, cut to a few rows (`feed/`). */
class OpenFeedsTest {
    @get:Rule val tmp = TemporaryFolder()
    private var now = Instant.parse("2026-12-22T16:30:00Z").toEpochMilli()
    private val asked = ArrayList<String>()

    private fun res(name: String) = checkNotNull(javaClass.getResource("/feed/$name.json")) { name }.readText()

    /** [web] = part of the address to the file that answers; anything else is a 404. */
    private fun feeds(web: Map<String, String>, on: (Feed) -> Boolean = { true }, status: Int = 200) = OpenFeeds(tmp.newFolder(), on, { now }) { url ->
        asked += url
        web.entries.firstOrNull { it.key in url }?.let { OpenFeeds.Reply(status, if (status == 200) res(it.value) else null) } ?: OpenFeeds.Reply(404, null)
    }

    private val parks = mapOf(
        "/live" to "tpw_live_de", "/entity/" to "tpw_park_de", "/destinations" to "tpw_destinations", "parks.json" to "qt_parks", "/parks/51/" to "qt_live_de", "/parks/5/" to "qt_live_us",
    )
    private val europaPark = LatLng(48.2661, 7.7220)

    @Test fun `a park has the waits of both feeds, each ride once`() = runBlocking {
        val w = RideWaits(feeds(parks)).of("Europa-Park", europaPark)!!
        assertEquals(listOf(Feed.THEME_PARKS, Feed.QUEUE_TIMES), w.credits)
        assertEquals("Voltron Nevera powered by Rimac", w.rides.first().name)
        assertEquals(30, w.rides.first().minutes)
        assertEquals(w.rides.size, w.rides.map { it.name.lowercase() }.toSet().size)
        assertTrue(w.rides.none { it.name == "Danube Steamer" }) // closed
        assertEquals(8, w.averageMin)
    }

    @Test fun `one switched off leaves the other, and only its credit`() = runBlocking {
        val w = RideWaits(feeds(parks, on = { it == Feed.QUEUE_TIMES })).of("EPCOT", LatLng(28.3747, -81.5494))!!
        assertEquals(listOf(Feed.QUEUE_TIMES), w.credits)
        assertEquals(RideWait("Test Track", 90), w.rides.first())
        assertTrue(asked.none { "themeparks" in it })
    }

    @Test fun `a park of the name somewhere else is not it, and old numbers are none`() = runBlocking {
        assertNull(RideWaits(feeds(parks)).of("Europa-Park", LatLng(38.5449, -121.7405)))
        now += 3_600_000L
        assertNull(RideWaits(feeds(parks)).of("Europa-Park", europaPark))
    }

    @Test fun `names agree by their telling words`() {
        assertTrue(RideWaits.sameName("Epcot", "EPCOT"))
        assertTrue(RideWaits.sameName("Alton Towers", "Alton Towers Resort"))
        assertFalse(RideWaits.sameName("Rulantica", "Europa-Park"))
        assertFalse(RideWaits.sameName("Theme Park", "Water Park"))
    }

    @Test fun `free spaces in Germany, Hong Kong and Singapore`() = runBlocking {
        now = Instant.parse("2026-12-22T17:18:30Z").toEpochMilli()
        val web = mapOf("parking-sites" to "mobidata", "data=info" to "hk_info", "data=vacancy" to "hk_vacancy", "datastore_search" to "sg_info", "carpark-availability" to "sg_vacancy")
        fun say(l: List<SpaceCount>) = l.map { "${it.name} ${it.free}/${it.total} ${it.hourly}" }.toSet()
        val p = ParkingSpaces(feeds(web))
        assertEquals(setOf("Parkgarage Landesbibliothek 115/266 null"), say(p.around(LatLng(48.7763, 9.1920))))
        // The first count there is an hour old, so only its price is shown.
        assertEquals(setOf("Telford Plaza I Carpark null/170 HK$22", "Choi Ying Estate Car Park 8/10 HK$20"), say(p.around(LatLng(22.3230, 114.2135))))
        val singapore = p.around(LatLng(1.3011, 103.8541))
        assertEquals(setOf(64 to 91, 167 to 216), singapore.map { it.free to it.total }.toSet())
        assertTrue("$singapore", singapore.any { it.name == "Blk 231 Bras Basah Basement Car Park" })
        assertTrue(p.around(LatLng(38.5449, -121.7405)).isEmpty())
        // Germany's server gets the point to three decimals.
        assertTrue(asked.first().contains("lat=48.776&lon=9.192&"))
    }

    @Test fun `a count goes to the lot on its spot, and one without a lot is added`() {
        val dest = LatLng(38.5449, -121.7405)
        fun lot(name: String?, lat: Double) = ParkingLot(name, LatLng(lat, -121.7405), 100.0, 2, ParkingKind.GARAGE, 200)
        fun count(name: String, lat: Double) = SpaceCount(name, LatLng(lat, -121.7405), 5, 200, 1L, null, Feed.MOBIDATA_BW)
        val out = ParkingSpaces.join(listOf(lot("Main", 38.5450), lot(null, 38.5470)), listOf(count("Garage", 38.5471), count("Other", 38.5490)), dest)
        assertEquals(listOf(null, "Garage", "Other"), out.map { it.now?.name })
        assertEquals("Other", out.last().lot.name)
    }

    @Test fun `a station in Portugal has its two prices, the source and the time`() = runBlocking {
        val all = FuelPt(feeds(mapOf("PesquisarPostos" to "dgeg"))).stations()!!
        val p = Place(id = "g:1", name = "Repsol", location = LatLng(41.1519, -8.6255), category = "Gas station", countryCode = "PT")
        val q = FuelPt.fill(listOf(p), all, now / 1000) { true }.single()
        assertEquals("\u20ac1.889/95 \u00b7 \u20ac1.989/Gas\u00f3leo", q.fuelPrice)
        assertEquals("DGEG", q.fuelSource)
        assertEquals(Instant.parse("2026-12-22T08:15:00Z").epochSecond, q.fuelPriceAt)
        val spain = listOf(p.copy(countryCode = "ES"))
        assertTrue(FuelPt.fill(spain, all, now / 1000) { true } === spain)
        assertNull(FuelPt.label(FuelPt.pick(p, all)!!, now / 1000 + 30 * 86_400))
    }

    @Test fun `a reply is kept, and a server that refuses is left alone`() = runBlocking {
        val f = feeds(mapOf("PesquisarPostos" to "dgeg"))
        assertNotNull(FuelPt(f).stations())
        assertNotNull(FuelPt(f).stations())
        assertEquals(1, asked.size)
        asked.clear()
        val no = feeds(mapOf("PesquisarPostos" to "dgeg"), status = 429)
        assertNull(FuelPt(no).stations())
        assertNull(FuelPt(no).stations())
        assertEquals(1, asked.size)
        now += OpenFeeds.QUIET_MS + 1
        assertNull(FuelPt(no).stations())
        assertEquals(2, asked.size)
    }
}
