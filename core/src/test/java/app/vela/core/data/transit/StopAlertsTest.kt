package app.vela.core.data.transit

import app.vela.core.config.CalibrationStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * A stop page's alerts against a small schedule over Davis, written the loose way some agencies do: the feed names a route by its
 * short name where the schedule's id is "22-1", and the agency by its name.
 */
class StopAlertsTest {
    private val tables = mapOf(
        "routes.txt" to "route_id,route_short_name,route_long_name,route_desc,route_type\n22-1,22,\"Downtown/Campus\",,3\n23-1,23,\"Mall, Campus\",,3\n",
        "stops.txt" to "stop_id,stop_code,stop_name,stop_lat,stop_lon\n101,101,\"Elm St @ 5th St\",  38.5400,  -121.7400\n102,102,\"Elm St @ 8th St\",38.5460,-121.7400\n",
        "agency.txt" to "agency_name,agency_url\n\"Davis Transit\",http://x\n",
    )
    private val index = GtfsIndex.parse(tables)
    private var clock = 1_800_000_000_000L
    private val asked = ArrayList<String>()

    private fun alert(title: String, vararg sels: ByteArray) = AlertBytes.alert(title, header = AlertBytes.tr("en" to title), sels = sels.toList())
    private fun feed(id: String, schedule: String = "https://$id.example.org/gtfs.zip", pad: Double = 0.1) =
        AlertFeeds.Feed(id, id, "US", "https://$id.example.org/alerts", schedule, 38.5 - pad, -121.8 - pad, 38.6 + pad, -121.7 + pad)

    private fun alerts(vararg entities: ByteArray, feeds: List<AlertFeeds.Feed> = listOf(feed("a")), moved: Map<String, String> = emptyMap(), fail: () -> Boolean = { false }) =
        StopAlerts(feeds, { clock }, { moved }, { u -> asked += u; check(!fail()); AlertBytes.feed(0L, *entities) }, { u -> asked += u; index })

    private fun StopAlerts.elm5(labels: List<String> = listOf("22"), googleOff: Boolean = false) =
        at(38.54001, -121.74001, "Elm St at 5th St", labels, "en", googleOff).map { it.header }

    @Test fun theStopItsLinesAndTheAgencyCountInThatOrder() {
        val s = alerts(
            alert("agency", AlertBytes.sel(agency = "Davis Transit")),
            alert("line", AlertBytes.sel(agency = "Davis Transit", route = "22")),
            alert("line here", AlertBytes.sel(route = "22", stop = "101")),
            alert("line elsewhere", AlertBytes.sel(route = "22", stop = "102")),
            alert("other line", AlertBytes.sel(route = "23-1")),
            alert("other agency", AlertBytes.sel(agency = "Sacramento Regional")),
            alert("one trip", AlertBytes.sel(route = "22", trip = "5001")),
        )
        assertEquals(listOf("line here", "line", "agency"), s.elm5())
    }

    @Test fun anAgencyIdTheScheduleDoesNotKnowIsPassedOverBesideALineOrStop() {
        val s = alerts(
            alert("line here", AlertBytes.sel(agency = "DT-BUS", route = "22", stop = "101")),
            alert("line", AlertBytes.sel(agency = "DT-BUS", route = "22")),
            alert("other line", AlertBytes.sel(agency = "DT-BUS", route = "23-1")),
            alert("whole agency", AlertBytes.sel(agency = "DT-BUS")),
        )
        assertEquals(listOf("line here", "line"), s.elm5())
        assertEquals(listOf("line here", "line"), s.line(38.54, -121.74, "22", "en", false).map { it.header })
    }

    @Test fun anotherAgencyOfTheSameScheduleStaysOut() {
        val two = GtfsIndex.parse(
            tables + ("agency.txt" to "agency_id,agency_name\nD,Davis Transit\nY,Yolo Bus\n") +
                ("routes.txt" to "route_id,agency_id,route_short_name,route_long_name,route_type\n22-1,D,22,Campus,3\n"),
        )
        val s = StopAlerts(listOf(feed("a")), { clock }, { emptyMap() }, { AlertBytes.feed(0L, alert("theirs", AlertBytes.sel(agency = "Y", route = "22"))) }, { two })
        assertTrue(s.elm5().isEmpty())
    }

    @Test fun aLineHasItsAlertsAtEveryStopAndNoOtherStopsOnes() {
        val s = alerts(
            alert("agency", AlertBytes.sel(agency = "Davis Transit")),
            alert("line", AlertBytes.sel(route = "22")),
            alert("line at 8th", AlertBytes.sel(route = "22", stop = "102")),
            alert("8th only", AlertBytes.sel(stop = "102")),
            alert("other line", AlertBytes.sel(route = "23-1")),
        )
        assertEquals(listOf("line", "line at 8th", "agency"), s.line(38.54, -121.74, "22", "en", false).map { it.header })
        assertTrue(s.line(38.54, -121.74, "99", "en", false).isEmpty())
    }

    @Test fun theMapGetsASignForAStopAndForANamedLine() {
        val s = alerts(
            alert("agency", AlertBytes.sel(agency = "Davis Transit")),
            alert("line", AlertBytes.sel(route = "22")),
            alert("5th", AlertBytes.sel(stop = "101")),
            alert("5th too", AlertBytes.sel(route = "22", stop = "101")),
            alert("8th", AlertBytes.sel(stop = "102")),
        )
        val at = app.vela.core.model.LatLng(38.543, -121.74)
        fun signs(north: Double) = s.onMap(38.53, -121.75, north, -121.73, mapOf("22" to at, "77" to at), "en", false).map { Triple(it.title, it.line, it.alerts.map { a -> a.header }) }
        assertEquals(listOf(Triple("Elm St @ 5th St", false, listOf("5th", "5th too")), Triple("22", true, listOf("line"))), signs(38.545))
        assertEquals(3, signs(38.55).size)
        assertTrue("a view over a degree wide", signs(39.6).isEmpty())
    }

    @Test fun aTripIsJudgedAtItsOwnTime() {
        val later = clock / 1000 + 7200
        val s = StopAlerts(listOf(feed("a")), { clock }, { emptyMap() }, { AlertBytes.feed(0L, alert("line", AlertBytes.sel(route = "22"))) }, { index })
        assertEquals(listOf("line"), s.at(38.54001, -121.74001, "Elm St at 5th St", listOf("22"), "en", false, later).map { it.header })
    }

    @Test fun aStopTheScheduleDoesNotKnowGetsNothing() {
        assertTrue(alerts(alert("agency", AlertBytes.sel(agency = "Davis Transit"))).at(38.58, -121.75, "Elsewhere", listOf("22"), "en", false).isEmpty())
    }

    @Test fun aFeedIsAskedOnceInThreeMinutesAndTheScheduleOnceADay() {
        val s = alerts(alert("line", AlertBytes.sel(route = "22")))
        s.elm5(); s.elm5()
        assertEquals(listOf("https://a.example.org/alerts", "https://a.example.org/gtfs.zip"), asked)
        clock += StopAlerts.TTL_MS
        s.elm5()
        assertEquals(3, asked.size)
    }

    @Test fun aFailedFeedIsLeftAloneForAWhile() {
        var down = true
        val s = alerts(alert("line", AlertBytes.sel(route = "22")), fail = { down })
        assertTrue(s.elm5().isEmpty())
        down = false
        assertTrue(s.elm5().isEmpty())
        assertEquals(1, asked.size)
        clock += StopAlerts.RETRY_MS
        assertEquals(listOf("line"), s.elm5())
    }

    @Test fun noScheduleIsReadForAFeedWithNothingInForce() {
        assertTrue(alerts().elm5().isEmpty())
        assertEquals(listOf("https://a.example.org/alerts"), asked)
    }

    @Test fun withGoogleOffAScheduleOnGooglesStorageIsNotRead() {
        val s = alerts(alert("line", AlertBytes.sel(route = "22")), feeds = listOf(feed("a", "https://storage.googleapis.com/x/gtfs.zip")))
        assertTrue(s.elm5(googleOff = true).isEmpty())
        assertTrue(asked.isEmpty())
        assertEquals(listOf("line"), s.elm5())
    }

    @Test fun theRemoteSettingsMoveAFeedOrLeaveItOut() {
        val c = CalibrationStore.parseBundle("""{"version": 99, "transitAlertFeeds": {"a": "https://new.example.org/x?y=1", "b": "", "c": "http://plain.example.org"}}""")!!
        assertEquals(mapOf("a" to "https://new.example.org/x?y=1", "b" to ""), c.transitAlertFeeds)
        val got = AlertFeeds.at(38.54, -121.74, listOf(feed("wide", pad = 0.3), feed("b"), feed("a", pad = 0.2)), c.transitAlertFeeds)
        assertEquals(listOf("https://new.example.org/x?y=1", "https://wide.example.org/alerts"), got.map { it.url })
    }

    @Test fun theShippedFeedsAreHttpsAndKeyless() {
        val feeds = AlertFeeds.shipped
        assertTrue("shipped: ${feeds.size}", feeds.size > 300)
        assertEquals(feeds.size, feeds.map { it.id }.toSet().size)
        assertTrue(feeds.none { Regex("(api_?key|token)=", RegexOption.IGNORE_CASE).containsMatchIn(it.url + it.scheduleUrl) })
        // One row for each feed: Bordeaux was in the list already, under its Transitous id.
        assertEquals(1, feeds.count { it.url.endsWith("a635ff4f-7515-4e4c-a755-7523bbdbe7c9") })
        assertTrue(feeds.any { it.id == "mdb-1721" && it.catalog })
        assertTrue(feeds.any { it.id == "mdb-1415" && !it.catalog })
        assertTrue(AlertFeeds.parse("not json").isEmpty())
        assertTrue(AlertFeeds.parse("""[{"id":"x","u":"http://a","b":[0,0,1,1]},{"id":"y","u":"https://a","b":[2,0,1,1]}]""").isEmpty())
    }

    @Test fun catalogFeedResolvesAtRuntimeOnceADayAndRemoteOverrideSkipsCatalog() {
        val catalogJson = """{"urls":{"direct_download":"https://resolved.example.org/alerts.pb","authentication_type":0}}"""
        assertEquals("https://resolved.example.org/alerts.pb", AlertFeeds.parseCatalogUrl(catalogJson))
        assertNull(AlertFeeds.parseCatalogUrl("""{"urls":{"direct_download":"https://resolved.example.org/alerts.pb","authentication_type":1}}"""))
        assertNull(AlertFeeds.parseCatalogUrl("""{"urls":{"direct_download":"http://resolved.example.org/alerts.pb","authentication_type":0}}"""))

        val catFeed = feed("cat").copy(url = "https://catalog.example.org/feed.json", catalog = true)
        val payload = AlertBytes.feed(0L, alert("line", AlertBytes.sel(route = "22")))
        val s = StopAlerts(
            feeds = listOf(catFeed),
            clock = { clock },
            moved = { emptyMap() },
            feedBytes = { u ->
                asked += u
                if (u == catFeed.url) catalogJson.toByteArray() else payload
            },
            schedule = { u -> asked += u; index },
        )
        assertEquals(listOf("line"), s.elm5())
        assertEquals(listOf("https://catalog.example.org/feed.json", "https://resolved.example.org/alerts.pb", "https://cat.example.org/gtfs.zip"), asked)

        // Alert refreshes after TTL_MS while catalog lookup remains cached for DAY_MS.
        clock += StopAlerts.TTL_MS
        assertEquals(listOf("line"), s.elm5())
        assertEquals(1, asked.count { it == catFeed.url })
        assertEquals(2, asked.count { it == "https://resolved.example.org/alerts.pb" })

        // Remote override clears catalog mode and fetches directly.
        asked.clear()
        val moved = StopAlerts(
            feeds = listOf(catFeed),
            clock = { clock },
            moved = { mapOf("cat" to "https://override.example.org/alerts.pb") },
            feedBytes = { u -> asked += u; payload },
            schedule = { u -> asked += u; index },
        )
        assertEquals(listOf("line"), moved.elm5())
        assertEquals(listOf("https://override.example.org/alerts.pb", "https://cat.example.org/gtfs.zip"), asked)
    }

    @Test fun aLabelNamesItsRoute() {
        assertEquals(listOf("22-1"), index.routesNamed("Route 22").map { it.id })
        assertEquals(listOf("22-1"), index.routesNamed("22 Downtown/Campus").map { it.id })
        assertEquals(listOf("23-1"), index.routesNamed("mall, campus").map { it.id })
        assertTrue(index.routesNamed("99").isEmpty())
        assertEquals(listOf(listOf("a", "12\" x"), listOf("b,c", "d\"e\nf")), GtfsIndex.csv("a,12\" x\r\n\"b,c\",\"d\"\"e\nf\"\n\n"))
    }

    private fun zip(): ByteArray = ByteArrayOutputStream().also { o ->
        ZipOutputStream(o).use { z ->
            z.putNextEntry(ZipEntry("shapes.txt")); z.write(ByteArray(300_000) { (it * 31 % 251).toByte() }); z.closeEntry()
            for ((n, t) in tables) { z.putNextEntry(ZipEntry(n)); z.write(t.toByteArray()); z.closeEntry() }
        }
    }.toByteArray()

    private class Server(val file: ByteArray, val ranges: Boolean) : GtfsZipTables.Source {
        var sent = 0
        var tag: String? = null
        override fun version(url: String) = tag
        override fun range(url: String, range: String, max: Int): Pair<Long, ByteArray> {
            check(ranges)
            val (a, b) = range.split('-')
            val from = if (a.isEmpty()) maxOf(0, file.size - b.toInt()) else a.toInt()
            return file.size.toLong() to file.copyOfRange(from, if (a.isEmpty()) file.size else minOf(file.size, b.toInt() + 1)).also { sent += it.size }
        }
        override fun stream(url: String): InputStream = ByteArrayInputStream(file)
    }

    private fun stopsZip(text: String) = ByteArrayOutputStream().also { o ->
        ZipOutputStream(o).use { z -> z.putNextEntry(ZipEntry("stops.txt")); z.write(text.toByteArray()); z.closeEntry() }
    }.toByteArray()

    @Test fun aCountrysStopsAreReadFromAFileAndFetchedAgainOnlyForANewVersion() {
        val rows = StringBuilder("stop_id,stop_name,stop_lat,stop_lon\n")
        for (i in 0 until 700_000) rows.append("s").append(i).append(",Stop ").append(i).append(',').append(i / 1000.0).append(",-121.74\n")
        val server = Server(stopsZip(rows.toString()), ranges = true).also { it.tag = "v1" }
        val root = kotlin.io.path.createTempDirectory("gtfs").toFile()
        try {
            val index = GtfsZipTables.index("https://x", server, root)
            assertEquals(setOf("s500"), index.stopsAt(null, 0.5, -121.74))
            assertEquals(listOf("Stop 699999"), index.find(listOf("s699999", "nowhere")).values.map { it.name })
            val sent = server.sent
            assertEquals("Stop 7", GtfsZipTables.index("https://x", server, root).stop("s7")?.name)
            assertEquals(sent, server.sent)
            server.tag = "v2"
            GtfsZipTables.index("https://x", server, root)
            assertTrue(server.sent > sent)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun aTableTooBigForThePhoneIsNotFetched() {
        val server = Server(stopsZip("stop_id\n" + "x".repeat(GtfsIndex.MAX_TABLE)), ranges = true)
        assertTrue(runCatching { GtfsZipTables.index("https://big", server) }.isFailure)
        assertTrue("sent ${server.sent}", server.sent < 100_000)
    }

    @Test fun theTablesComeOutOfAZipByRangesAndElseFromItsStart() {
        val server = Server(zip(), ranges = true)
        assertEquals(2, GtfsZipTables.index("https://x", server).routes.size)
        assertTrue("sent ${server.sent} of ${server.file.size}", server.sent < 100_000)
        val plain = GtfsZipTables.index("https://x", Server(zip(), ranges = false))
        assertEquals(listOf(2, 2), listOf(plain.routes.size, plain.stops.size))
        assertNull(GtfsIndex.atMost(ByteArrayInputStream(ByteArray(2_000)), 1_000))
    }
}
