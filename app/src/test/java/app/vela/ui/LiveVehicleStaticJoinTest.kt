package app.vela.ui

import app.vela.core.data.NoGoogle
import app.vela.core.data.transit.FeedCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.StringReader

/** Why a live vehicle found no line name in the 2026-12-02 sweep: padded schedule ids, and a catalog mirror a timetable period behind the agency's file. */
class LiveVehicleStaticJoinTest {
    @Test fun paddedRouteIdsMeetTheLiveId() {
        val csv = "route_id,route_short_name,route_long_name,route_type\n     17563,01,WINTER PK/MAITLAND CENTER,3\n10T0001C1  ,\"C1  \",Principe Pio,2\n"
        val routes = VehicleSchedule.parseRoutesCsv(BufferedReader(StringReader(csv)))
        assertEquals("01", routes["17563"]?.label)
        assertEquals("C1", routes["10T0001C1"]?.label)
    }

    @Test fun mirrorFirstThenTheAgencyFile() {
        val feed = LiveVehicles.Feed("f", 0.0, 0.0, 1.0, 1.0, "v", "https://mirror.example/s.zip", staticDirectUrl = "https://agency.example/gtfs.zip")
        assertEquals(listOf("https://mirror.example/s.zip", "https://agency.example/gtfs.zip"), VehicleSchedule.staticUrls(feed, false))
        assertEquals(listOf("https://agency.example/gtfs.zip", "https://mirror.example/s.zip"), VehicleSchedule.staticUrls(feed, true))
        assertEquals(listOf("https://mirror.example/s.zip"), VehicleSchedule.staticUrls(feed.copy(staticDirectUrl = ""), true))
    }

    @Test fun withoutGoogleItsStorageIsNeverAsked() {
        val before = NoGoogle.enabled
        NoGoogle.enabled = true
        try {
            val e = runCatching { VehicleFeedReader.open("https://storage.googleapis.com/storage/v1/b/mdb-latest/o/x.zip") }.exceptionOrNull()
            assertEquals("not asked: storage.googleapis.com is Google's", e?.message)
        } finally { NoGoogle.enabled = before }
    }

    @Test fun aBuiltInFeedReplacesItsOwnRowOfTheCatalog() {
        val davis = LiveVehicles.Feed("davis", 38.4, -121.9, 38.7, -121.6, "https://davis.example/v.pb", "https://davis.example/gtfs.zip")
        val row = FeedCatalog.Entry("1", "p", "v", "https://mirror.example/s.zip", 38.5, -121.8, 38.6, -121.7, "http://davis.example/gtfs.zip")
        val elsewhere = row.copy(id = "2", south = 41.0, north = 41.1)
        assertEquals(listOf("mdb-2"), LiveVehicles.mergeFeeds(listOf(row, elsewhere), listOf(davis)).map { it.id })
        assertEquals(listOf("mdb-1", "mdb-2"), LiveVehicles.mergeFeeds(listOf(row, elsewhere), emptyList()).map { it.id })
    }

    @Test fun catalogFeedKeepsItsOwnAddressOnlyWhenDifferent() {
        val e = FeedCatalog.Entry("1", "p", "v", "https://mirror.example/s.zip", 0.0, 0.0, 1.0, 1.0, "https://agency.example/gtfs.zip")
        val same = e.copy(staticDirectUrl = "https://mirror.example/s.zip/")
        val out = LiveVehicles.mergeFeeds(listOf(e, same.copy(id = "2")))
        assertEquals("https://agency.example/gtfs.zip", out[0].staticDirectUrl)
        assertTrue(out[1].staticDirectUrl.isEmpty())
    }
}
