package app.vela.core

import app.vela.core.data.transit.FeedCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The catalog filter: which live vehicle rows become feeds, and where their service area comes
 *  from. Invented rows around Davis and Sacramento, with the catalog's real header. */
class FeedCatalogTest {
    private val header = "mdb_source_id,data_type,entity_type,location.country_code,location.subdivision_name," +
        "location.municipality,provider,is_official,is_producer_url_unstable,is_seasonal,name,note," +
        "feed_contact_email,static_reference,urls.direct_download,urls.authentication_type," +
        "urls.authentication_info,urls.api_key_parameter_name,urls.latest,urls.license," +
        "location.bounding_box.minimum_latitude,location.bounding_box.maximum_latitude," +
        "location.bounding_box.minimum_longitude,location.bounding_box.maximum_longitude," +
        "location.bounding_box.extracted_on,status,features,redirect.id,redirect.comment"
    private val cols = header.split(',')

    /** One quoted CSV row; unnamed columns stay empty. */
    private fun row(vararg v: Pair<String, String>): String {
        val m = v.toMap()
        require(m.keys.all { it in cols }) { "unknown column in ${m.keys}" }
        return cols.joinToString(",") { "\"" + (m[it] ?: "").replace("\"", "\"\"") + "\"" }
    }

    private fun schedule(id: String, provider: String, s: String, n: String, w: String, e: String,
                         direct: String, latest: String = "") = row(
        "mdb_source_id" to id, "data_type" to "gtfs", "provider" to provider,
        "urls.direct_download" to direct, "urls.latest" to latest,
        "location.bounding_box.minimum_latitude" to s, "location.bounding_box.maximum_latitude" to n,
        "location.bounding_box.minimum_longitude" to w, "location.bounding_box.maximum_longitude" to e,
    )

    private fun live(id: String, provider: String, ref: String, url: String = "https://rt.test/$id.pb",
                     auth: String = "", status: String = "", entity: String = "vp") = row(
        "mdb_source_id" to id, "data_type" to "gtfs-rt", "entity_type" to entity, "provider" to provider,
        "static_reference" to ref, "urls.direct_download" to url,
        "urls.authentication_type" to auth, "status" to status,
    )

    private fun catalog(vararg rows: String) = (listOf(header) + rows).joinToString("\r\n") + "\r\n"

    private val davis = schedule("100", "Davis Test Transit", "38.50", "38.58", "-121.80", "-121.68", "https://davis.test/gtfs.zip")
    private val sacramento = schedule(
        "101", "Sacramento Test Transit", "38.40", "38.70", "-121.60", "-121.30",
        "https://sac.test/gtfs.zip", latest = "https://mirror.test/sac-latest.zip",
    )
    private val wide = schedule("102", "Wide Test Transit", "30.0", "50.0", "-131.0", "-111.0", "https://wide.test/gtfs.zip")

    @Test fun `a keyless live feed with a good schedule row is kept with the schedule's box`() {
        val out = FeedCatalog.parse(catalog(davis, live("200", "Davis Test Transit", "100")))
        assertEquals(1, out.size)
        val e = out.single()
        assertEquals("200", e.id)
        assertEquals("Davis Test Transit", e.provider)
        assertEquals("https://rt.test/200.pb", e.vehiclesUrl)
        assertEquals("https://davis.test/gtfs.zip", e.staticGtfsUrl)
        assertEquals(38.50, e.south, 1e-9); assertEquals(38.58, e.north, 1e-9)
        assertEquals(-121.80, e.west, 1e-9); assertEquals(-121.68, e.east, 1e-9)
    }

    @Test fun `a zero authentication type counts as keyless and a keyed feed is dropped`() {
        val out = FeedCatalog.parse(catalog(
            davis,
            live("200", "Davis Test Transit", "100", auth = "0"),
            live("201", "Davis Test Transit", "100", auth = "2"),
            live("202", "Davis Test Transit", "100", auth = "1"),
        ))
        assertEquals(listOf("200"), out.map { it.id })
    }

    @Test fun `deprecated and inactive feeds are dropped`() {
        val out = FeedCatalog.parse(catalog(
            davis,
            live("200", "Davis Test Transit", "100", status = "deprecated"),
            live("201", "Davis Test Transit", "100", status = "inactive"),
            live("202", "Davis Test Transit", "100", status = "active"),
        ))
        assertEquals(listOf("202"), out.map { it.id })
    }

    @Test fun `a feed with no usable schedule reference is dropped`() {
        val out = FeedCatalog.parse(catalog(
            davis,
            live("200", "Davis Test Transit", ""),
            live("201", "Davis Test Transit", "999"),
            live("202", "Davis Test Transit", "999|100"),
        ))
        // 202 takes the first reference that exists
        assertEquals(listOf("202"), out.map { it.id })
    }

    @Test fun `a schedule box twenty degrees wide is dropped`() {
        val out = FeedCatalog.parse(catalog(wide, davis, live("200", "Wide Test Transit", "102"), live("201", "Davis Test Transit", "100")))
        assertEquals(listOf("201"), out.map { it.id })
    }

    @Test fun `only live vehicle rows with a download address are kept`() {
        val out = FeedCatalog.parse(catalog(
            davis,
            live("200", "Davis Test Transit", "100", entity = "tu"),
            live("201", "Davis Test Transit", "100", entity = "tu|vp|sa"),
            live("202", "Davis Test Transit", "100", url = ""),
            davis.replace("\"100\"", "\"103\""), // a schedule row alone is not a feed
        ))
        assertEquals(listOf("201"), out.map { it.id })
    }

    @Test fun `a quoted provider with a comma and a doubled quote parses right`() {
        val raw = "\"Sacramento \"\"Test\"\" Transit, Inc.\""
        val text = catalog(sacramento, live("200", "x", "101")).replace("\"x\"", raw)
        val e = FeedCatalog.parse(text).single()
        assertEquals("Sacramento \"Test\" Transit, Inc.", e.provider)
    }

    @Test fun `urls latest is preferred over direct download and the direct address is kept too`() {
        val e = FeedCatalog.parse(catalog(sacramento, live("200", "Sacramento Test Transit", "101"))).single()
        assertEquals("https://mirror.test/sac-latest.zip", e.staticGtfsUrl)
        assertEquals("https://sac.test/gtfs.zip", e.staticDirectUrl)
    }

    @Test fun `a schedule row with no address at all drops the feed`() {
        val bare = schedule("100", "Davis Test Transit", "38.50", "38.58", "-121.80", "-121.68", direct = "")
        assertTrue(FeedCatalog.parse(catalog(bare, live("200", "Davis Test Transit", "100"))).isEmpty())
    }

    @Test fun `a non numeric box drops the feed`() {
        val bad = schedule("100", "Davis Test Transit", "n/a", "38.58", "-121.80", "-121.68", "https://davis.test/gtfs.zip")
        assertTrue(FeedCatalog.parse(catalog(bad, live("200", "Davis Test Transit", "100"))).isEmpty())
    }

    @Test fun `the csv reader handles quotes commas line breaks and a blank trailing line`() {
        val rows = FeedCatalog.readCsv("a,b,c\n\"x,1\",\"he said \"\"hi\"\"\",\"two\nlines\"\r\n\r\nlast,,\n")
        assertEquals(3, rows.size)
        assertEquals(listOf("a", "b", "c"), rows[0])
        assertEquals(listOf("x,1", "he said \"hi\"", "two\nlines"), rows[1])
        assertEquals(listOf("last", "", ""), rows[2])
        assertNotNull(FeedCatalog.parse(""))
    }

    @Test fun `a stray quote inside an unquoted field stays literal and later rows survive`() {
        val rows = FeedCatalog.readCsv("""a,b
Route 12" Express,x
next,y
""")
        assertEquals(3, rows.size)
        assertEquals(listOf("""Route 12" Express""", "x"), rows[1])
        assertEquals(listOf("next", "y"), rows[2])
    }

    @Test fun `a keyed schedule without a mirror drops the feed but a mirrored one stays`() {
        fun keyed(id: String, latest: String) = row(
            "mdb_source_id" to id, "data_type" to "gtfs", "provider" to "Keyed Transit",
            "urls.direct_download" to "https://keyed.test/gtfs.zip", "urls.latest" to latest, "urls.authentication_type" to "1",
            "location.bounding_box.minimum_latitude" to "38.50", "location.bounding_box.maximum_latitude" to "38.58",
            "location.bounding_box.minimum_longitude" to "-121.80", "location.bounding_box.maximum_longitude" to "-121.68",
        )
        val out = FeedCatalog.parse(catalog(
            keyed("110", ""), keyed("111", "https://mirror.test/keyed.zip"),
            live("200", "Keyed Transit", "110"), live("201", "Keyed Transit", "111"),
        ))
        assertEquals(listOf("201"), out.map { it.id })
    }

    @Test fun `schedule addresses match with the scheme and a trailing slash ignored`() {
        assertTrue(FeedCatalog.sameAddress("https://sched.test/a.zip", "http://SCHED.test/a.zip/"))
        assertTrue(!FeedCatalog.sameAddress("https://sched.test/a.zip", "https://sched.test/b.zip"))
        assertTrue(!FeedCatalog.sameAddress("", ""))
    }

    // ---- baked boxes for schedule rows with no box ----

    private val davisBox = FeedCatalog.Box(38.4821, -121.8176, 38.5979, -121.6624)

    @Test fun `a schedule row with no box takes the baked box of the live feed id`() {
        val bare = schedule("100", "Davis Test Transit", "", "", "", "", "https://davis.test/gtfs.zip")
        val e = FeedCatalog.parse(catalog(bare, live("200", "Davis Test Transit", "100")), mapOf("200" to davisBox)).single()
        assertEquals("200", e.id)
        assertEquals(38.4821, e.south, 1e-9); assertEquals(38.5979, e.north, 1e-9)
        assertEquals(-121.8176, e.west, 1e-9); assertEquals(-121.6624, e.east, 1e-9)
        assertEquals("https://davis.test/gtfs.zip", e.staticGtfsUrl)
    }

    @Test fun `a box the catalog carries wins over a baked one`() {
        val other = FeedCatalog.Box(10.0, 10.0, 11.0, 11.0)
        val e = FeedCatalog.parse(catalog(davis, live("200", "Davis Test Transit", "100")), mapOf("200" to other)).single()
        assertEquals(38.50, e.south, 1e-9); assertEquals(-121.68, e.east, 1e-9)
    }

    @Test fun `a catalog box wider than the limit is replaced by the baked one and with none the feed is dropped`() {
        val text = catalog(wide, live("200", "Wide Test Transit", "102"), live("201", "Wide Test Transit", "102"))
        val e = FeedCatalog.parse(text, mapOf("200" to davisBox)).single()
        assertEquals("200", e.id)
        assertEquals(38.4821, e.south, 1e-9); assertEquals(38.5979, e.north, 1e-9)
        assertEquals(-121.8176, e.west, 1e-9); assertEquals(-121.6624, e.east, 1e-9)
        assertEquals("https://wide.test/gtfs.zip", e.staticGtfsUrl)
        assertTrue(FeedCatalog.parse(text, emptyMap()).isEmpty())
    }

    @Test fun `a catalog box exactly at the limit is not replaced and a too wide baked box does not rescue a wide one`() {
        val atLimit = schedule("103", "Edge Test Transit", "38.0", "50.0", "-121.8", "-109.8", "https://edge.test/gtfs.zip") // 12 x 12
        val other = FeedCatalog.Box(10.0, 10.0, 11.0, 11.0)
        val e = FeedCatalog.parse(catalog(atLimit, live("200", "Edge Test Transit", "103")), mapOf("200" to other)).single()
        assertEquals(38.0, e.south, 1e-9); assertEquals(-109.8, e.east, 1e-9)
        val tooWide = FeedCatalog.Box(30.0, -131.0, 50.0, -111.0)
        assertTrue(FeedCatalog.parse(catalog(wide, live("200", "Wide Test Transit", "102")), mapOf("200" to tooWide)).isEmpty())
    }

    @Test fun `no box and no baked entry for that id drops the feed`() {
        val bare = schedule("100", "Davis Test Transit", "", "", "", "", "https://davis.test/gtfs.zip")
        val text = catalog(bare, live("200", "Davis Test Transit", "100"), live("201", "Davis Test Transit", "100"))
        assertEquals(listOf("201"), FeedCatalog.parse(text, mapOf("201" to davisBox)).map { it.id })
        assertTrue(FeedCatalog.parse(text, emptyMap()).isEmpty())
    }

    @Test fun `a baked box that is itself too wide or inverted is dropped`() {
        val bare = schedule("100", "Davis Test Transit", "", "", "", "", "https://davis.test/gtfs.zip")
        val text = catalog(bare, live("200", "Davis Test Transit", "100"), live("201", "Davis Test Transit", "100"))
        val baked = mapOf("200" to FeedCatalog.Box(30.0, -131.0, 50.0, -111.0), "201" to FeedCatalog.Box(38.6, -121.6, 38.5, -121.7))
        assertTrue(FeedCatalog.parse(text, baked).isEmpty())
    }

    @Test fun `baked boxes parse from json and skip malformed entries`() {
        val m = FeedCatalog.parseBoxes("""{"1":[38.4,-121.8,38.6,-121.6],"2":[1,2,3],"3":["a",1,2,3],"4":[1,2,3,4]}""")
        assertEquals(setOf("1", "4"), m.keys)
        assertEquals(FeedCatalog.Box(38.4, -121.8, 38.6, -121.6), m["1"])
        assertTrue(FeedCatalog.parseBoxes("not json").isEmpty())
        assertTrue(FeedCatalog.parseBoxes("[1,2]").isEmpty())
    }

    @Test fun `the shipped baked boxes load and each one is a usable area`() {
        val m = FeedCatalog.bakedBoxes
        assertTrue("shipped boxes: ${m.size}", m.size >= 40)
        for (id in listOf("1646", "1797", "1801", "1803")) assertNotNull("wide feed $id has a box", m[id]) // OVapi, Go-Ahead, Vy Buss, Vy Express
        for ((id, b) in m) {
            assertTrue("$id inverted", b.south < b.north && b.west < b.east)
            assertTrue("$id too wide", b.north - b.south <= FeedCatalog.MAX_SPAN_DEG && b.east - b.west <= FeedCatalog.MAX_SPAN_DEG)
            assertTrue("$id off the globe", b.south >= -90 && b.north <= 90 && b.west >= -180 && b.east <= 180)
        }
    }

    // ---- invalid boxes ----

    @Test fun `box validation rejects zeros, inversion, a point, nonfinite and off-globe values`() {
        fun v(s: Double, w: Double, n: Double, e: Double) = FeedCatalog.validBox(FeedCatalog.Box(s, w, n, e))
        assertTrue(v(38.5, -121.8, 38.6, -121.7))
        assertTrue(!v(0.0, 0.0, 0.0, 0.0))
        assertTrue(!v(38.6, -121.8, 38.5, -121.7))
        assertTrue(!v(38.5, -121.8, 38.5001, -121.7999))
        assertTrue(!v(Double.NaN, -121.8, 38.6, -121.7))
        assertTrue(!v(38.5, -190.0, 38.6, -121.7))
        assertTrue(v(38.5, -121.8, 38.5001, -121.7)) // one axis over 1 km is a service area
    }

    @Test fun `an all zero schedule box is no box, the baked one stands in and with none the feed is unknown`() {
        val zero = schedule("100", "Davis Test Transit", "0", "0", "0", "0", "https://davis.test/gtfs.zip")
        val text = catalog(zero, live("200", "Davis Test Transit", "100"))
        assertEquals(davisBox.south, FeedCatalog.parse(text, mapOf("200" to davisBox)).single().south, 1e-9)
        assertTrue(FeedCatalog.parse(text, emptyMap()).isEmpty())
        val unknown = FeedCatalog.parse(text, emptyMap(), unknownBox = true).single()
        assertEquals("200", unknown.id)
        assertTrue(!unknown.boxKnown)
        assertTrue(FeedCatalog.parse(text, mapOf("200" to davisBox), unknownBox = true).isEmpty())
    }

    @Test fun `a catalog box too wide with no baked box is not an unknown box feed`() {
        assertTrue(FeedCatalog.parse(catalog(wide, live("200", "Wide Test Transit", "102")), emptyMap(), unknownBox = true).isEmpty())
    }

    @Test fun `a box learned from vehicle positions is padded and ignores a far outlier`() {
        val pts = listOf(38.50 to -121.80, 38.58 to -121.68, 38.55 to -121.75, 0.0 to 0.0, 60.0 to 10.0)
        val b = FeedCatalog.boxFromPositions(pts)!!
        assertTrue(b.south < 38.50 && b.south > 38.47)
        assertTrue(b.north > 38.58 && b.north < 38.61)
        assertTrue(b.west < -121.80 && b.east > -121.68)
        assertTrue(FeedCatalog.boxFromPositions(emptyList()) == null)
        assertTrue(FeedCatalog.boxFromPositions(listOf(38.5 to -121.8)) != null) // a single vehicle still pads to a 4 km box
    }

    @Test fun `the shipped box table gives the Belgian national feed a box over Brussels`() {
        val b = FeedCatalog.bakedBoxes["3687"]!!
        assertTrue(50.8 in b.south..b.north && 4.35 in b.west..b.east)
    }
}
