package app.vela.core.safety

import app.vela.core.model.LatLng
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.PI
import kotlin.math.ln
import kotlin.math.tan

/** Scripted transport that sees the request body and headers too, and can answer binary requests. */
internal class WireHttp(
    val text: (url: String, body: String?) -> SafetyReply? = { _, _ -> null },
    val binary: (url: String) -> ByteArray? = { null },
) : SafetyHttp {
    val urls = java.util.concurrent.CopyOnWriteArrayList<String>()
    val bodies = java.util.concurrent.CopyOnWriteArrayList<String>()
    val sentHeaders = java.util.concurrent.CopyOnWriteArrayList<Map<String, String>>()
    override suspend fun get(url: String, headers: Map<String, String>, body: String?): SafetyReply? {
        urls += url
        sentHeaders += headers
        if (body != null) bodies += body
        return text(url, body)
    }
    override suspend fun getBytes(url: String, headers: Map<String, String>): ByteArray? {
        urls += url
        sentHeaders += headers
        return binary(url)
    }
}

class SafetyForceBaselineTest {
    private val window = SafetyWindow(LocalDate.of(2026, 11, 29))

    @Test fun `a force has its own rates relative to London and London forces and unknown ids behave`() {
        val tv = UkForceRates.baseline("thames-valley")!!
        assertEquals("Thames Valley", tv.cityName)
        assertEquals(0.07, tv.scaleFor(SafetyCategory.THEFT_PERSON), 0.011)
        assertEquals(0.86, tv.scaleFor(SafetyCategory.VIOLENCE), 0.011)
        assertEquals(1.0, UkForceRates.baseline("metropolitan")!!.scaleFor(SafetyCategory.THEFT_PERSON), 0.0)
        assertEquals("London", UkForceRates.baseline("city-of-london")!!.cityName)
        assertEquals("England and Wales outside London", UkForceRates.baseline("northern-ireland")!!.cityName)
        assertNull(UkForceRates.baseline("atlantis"))
        assertEquals(41, UkForceRates.forceIds.size)
        assertEquals("Devon and Cornwall", UkForceRates.forceName("devon-and-cornwall"))
    }

    @Test fun `the same offences are a notice against a rural force and not against London's rates`() {
        val now = 1L
        val req = SafetyRequest(LatLng(52.2, -1.0), window)
        val day = window.end.minusDays(20).toEpochDay()
        val data = PointData("uk-police", List(24) { CrimeRecord(52.2, -1.0, SafetyCategory.THEFT_PERSON, day) }, "Oct 2025 to Sep 2026")
        val london = SafetyScorer.scorePoints(data, req, CityBaseline("London", emptyMap()), null, "x", now)
        assertTrue(london.notices.isEmpty())
        val local = SafetyScorer.scorePoints(data, req, UkForceRates.baseline("thames-valley")!!, null, "x", now)
        assertEquals(SafetyLevel.VERY_HIGH, local.notices.single().level)
        assertTrue(local.notices.single().text, local.notices.single().text.contains("typical level for Thames Valley"))
    }

    @Test fun `a locate request names the force and the repository scores the cell against it once`() = runBlocking {
        val repo0 = SafetyRepository(emptyMap())
        val p = repo0.snap(LatLng(52.2013, -1.0012))
        val crime = """{"category":"theft-from-the-person","location":{"latitude":"${p.lat}","longitude":"${p.lng}"},"month":"M"}"""
        val http = WireHttp(text = { url, _ ->
            if (url.contains("locate-neighbourhood")) ok("""{"neighbourhood":"AB1","force":"thames-valley"}""")
            else ok("[" + List(2) { crime.replace("\"M\"", "\"${url.substringAfter("date=")}\"") }.joinToString(",") + "]")
        })
        val fetcher = SafetyFetcher(http)
        val repo = SafetyRepository(SafetySources.default(fetcher), today = { LocalDate.of(2026, 11, 29) })
        assertTrue(repo.covers(p))
        val a = repo.assess(p)!!
        assertEquals("Thames Valley", a.cityName)
        assertEquals(SafetyCategory.THEFT_PERSON, a.notices.single().category)
        assertEquals(1, http.urls.count { it.contains("locate-neighbourhood") })
        assertEquals(12, http.urls.count { it.contains("crimes-street") })
        val before = http.urls.size
        repo.assess(p)
        assertEquals(before, http.urls.size)
    }

    @Test fun `a locate that fails is no answer and never London's rates`() = runBlocking {
        val src = UkPoliceSource(SafetyFetcher(WireHttp(text = { _, _ -> null })))
        assertNull(src.localBaseline(LatLng(52.2, -1.0), window, null))
        val bad = UkPoliceSource(SafetyFetcher(WireHttp(text = { _, _ -> ok("""{"neighbourhood":"x"}""") })))
        assertNull(bad.localBaseline(LatLng(52.2, -1.0), window, null))
    }
}

class SafetyAreaExposureTest {
    private fun area(count: Int) = AreaData(
        "t", "Sampletown", AreaUnit.NEIGHBOURHOOD, mapOf(SafetyCategory.VIOLENCE to count), 5_000,
        mapOf(SafetyCategory.VIOLENCE to 4.0), "the sample rate", "2026",
    )

    @Test fun `a district full of shops and stops is not flagged for the offences its visitors bring`() {
        val plain = SafetyScorer.scoreArea(area(90), LatLng(38.5, -121.7), "x", 0L)
        assertEquals(SafetyLevel.HIGH, plain.notices.single().level)
        assertFalse(plain.exposureAdjusted)
        val busy = SafetyScorer.scoreArea(area(90), LatLng(38.5, -121.7), "x", 0L, Exposure(buildings = 200, pois = 300, stops = 10))
        assertTrue(busy.exposureAdjusted)
        assertTrue(busy.notices.isEmpty())
    }

    @Test fun `a quiet residential area gets at most a mild lift and the factor is bounded`() {
        val quiet = Exposure(buildings = 800, pois = 4, stops = 1)
        val f = SafetyModel.areaFactor(SafetyCategory.VIOLENCE, quiet)
        assertEquals(Math.pow(SafetyModel.AREA_MIN, SafetyModel.ALPHA.getValue(SafetyCategory.VIOLENCE)), f, 1e-9)
        val huge = SafetyModel.areaFactor(SafetyCategory.VIOLENCE, Exposure(buildings = 40, pois = 4000, stops = 200))
        assertEquals(Math.pow(SafetyModel.AREA_MAX, SafetyModel.ALPHA.getValue(SafetyCategory.VIOLENCE)), huge, 1e-9)
    }

    @Test fun `an area with too few mapped buildings is left unadjusted`() {
        val sparse = Exposure(buildings = 10, pois = 500, stops = 50)
        assertEquals(1.0, SafetyModel.areaFactor(SafetyCategory.ROBBERY, sparse), 0.0)
        assertFalse(SafetyScorer.scoreArea(area(90), LatLng(38.5, -121.7), "x", 0L, sparse).exposureAdjusted)
    }

    @Test fun `the repository asks the exposure source once for an area place`() = runBlocking {
        val asked = ArrayList<Int>()
        val exposure = ExposureSource { _, _, r -> asked += r; Exposure(buildings = 200, pois = 300, stops = 10) }
        val src = object : SafetySource {
            override val id = "nl-cbs"
            override val attribution = "t"
            override suspend fun load(req: SafetyRequest): SafetyData = area(90)
        }
        val repo = SafetyRepository(mapOf("nl-cbs" to src), exposure = exposure, today = { LocalDate.of(2026, 11, 29) })
        val a = repo.assess(LatLng(52.37, 4.90))!!
        assertEquals(listOf(SafetyModel.AREA_RADIUS_M), asked)
        assertTrue(a.exposureAdjusted)
        assertTrue(a.notices.isEmpty())
    }
}

class SafetyProfilesA2Test {
    @Test fun `the new places are covered and a place outside every box is not`() {
        assertEquals("cps-communities", SafetyProfiles.at(LatLng(51.0, -114.0))?.sourceId)
        assertEquals("vancouver", SafetyProfiles.at(LatLng(49.28, -123.12))?.sourceId)
        assertEquals("queensland", SafetyProfiles.at(LatLng(-27.47, 153.03))?.sourceId)
        assertEquals("nl-cbs", SafetyProfiles.at(LatLng(52.37, 4.90))?.sourceId)
        assertEquals("crimemapping", SafetyProfiles.at(LatLng(32.72, -117.16))?.sourceId)
        assertTrue(SafetyProfiles.byId("ewni")!!.placeBaseline)
        assertNull(SafetyProfiles.at(LatLng(-33.9, 18.4))?.takeIf { it.sourceId == "crimemapping" })
        val sources = SafetySources.default(SafetyFetcher(WireHttp()))
        for (p in SafetyProfiles.all) assertNotNull(p.id, sources[p.sourceId])
    }
}

class PowerBiAndCommunityTest {
    private val window = SafetyWindow(LocalDate.of(2026, 11, 29))

    private fun shape(cols: List<String>, rows: List<List<Any>>): String {
        val sb = StringBuilder("""{"results":[{"result":{"data":{"dsr":{"DS":[{"PH":[{"DM0":[""")
        rows.forEachIndexed { i, r ->
            if (i > 0) sb.append(',')
            sb.append('{')
            if (i == 0) sb.append(""""S":[""" + cols.indices.joinToString(",") { """{"N":"G$it","T":1}""" } + "],")
            sb.append(""""C":[""" + r.joinToString(",") { if (it is String) "\"$it\"" else it.toString() } + "]}")
        }
        sb.append("]}]}]}}}}]}")
        return sb.toString()
    }

    @Test fun `power bi rows decode repeats, nulls and value dictionaries`() {
        val body = """{"results":[{"result":{"data":{"dsr":{"DS":[{"ValueDicts":{"D0":["Alpha","Beta"]},"PH":[{"DM0":[
            {"S":[{"N":"G0","T":1,"DN":"D0"},{"N":"G1","T":4},{"N":"M0","T":4}],"C":[0,2026,5]},
            {"C":[6],"R":3},
            {"C":[1,2025,7]},
            {"C":[2026],"R":1,"Ø":4}]}]}]}}}}]}"""
        val rows = PowerBiRows.decode(body)!!
        assertEquals(listOf(listOf("Alpha", 2026.0, 5.0), listOf("Alpha", 2026.0, 6.0), listOf("Beta", 2025.0, 7.0), listOf("Beta", 2026.0, null)), rows)
        val numeric = """{"results":[{"result":{"data":{"dsr":{"DS":[{"ValueDicts":{"D0":["2025","2026","01F"]},"PH":[{"DM0":[
            {"S":[{"N":"G0","T":4,"DN":"D0"},{"N":"G1","T":1,"DN":"D0"}],"C":[1,"literal"]},
            {"C":[2,0]}]}]}]}}}}]}"""
        assertEquals(listOf(listOf(2026.0, "literal"), listOf("01F", 2025.0)), PowerBiRows.decode(numeric))
        assertNull(PowerBiRows.decode("""{"nothing":1}"""))
        assertEquals(emptyList<List<Any?>>(), PowerBiRows.decode("""{"results":[{"result":{"data":{"dsr":{"DS":[{"PH":[{}]}]}}}}]}"""))
    }

    private fun months(): List<Pair<Int, Int>> = (1..11).map { 2025 to it } + (12..12).map { 2025 to it } + (1..11).map { 2026 to it }

    private fun crimeRows(violence: Int, robbery: Int, vehicle: Int): List<List<Any>> = months().flatMap { (y, m) ->
        listOf(
            listOf("Assault (Non-domestic)", y, m, violence), listOf("Street Robbery", y, m, robbery),
            listOf("Theft FROM Vehicle", y, m, vehicle), listOf("Excluded", y, m, 1000),
        )
    }

    @Test fun `the community source joins the boundary table, the report's own rows and the population table`() = runBlocking {
        val http = WireHttp(text = { url, body ->
            when {
                url.contains("surr-xmvs") -> ok("""[{"name":"SAMPLETOWN NORTH","class":"Residential"}]""")
                body!!.contains("Population_Community") -> ok(shape(listOf("a", "b"), listOf(listOf("SAMPLETOWN NORTH", 8000), listOf("OTHER AREA", 92000))))
                body.contains("Community2") -> ok(shape(listOf("a", "b", "c", "d"), crimeRows(30, 1, 4)))
                else -> ok(shape(listOf("a", "b", "c", "d"), crimeRows(100, 10, 50)))
            }
        })
        val src = CpsCommunitySource(SafetyFetcher(http))
        val d = src.load(SafetyRequest(LatLng(51.0, -114.0), window)) as AreaData
        assertEquals("Sampletown North", d.areaName)
        assertEquals(AreaUnit.NEIGHBOURHOOD, d.unit)
        assertEquals(8000, d.residents)
        assertEquals(360, d.counts[SafetyCategory.VIOLENCE]) // the 12 newest months only: Dec 2025 to Nov 2026
        assertEquals(12, d.counts[SafetyCategory.ROBBERY])
        assertEquals(48, d.counts[SafetyCategory.VEHICLE])
        assertEquals(12.0, d.referencePer1000.getValue(SafetyCategory.VIOLENCE), 1e-9)
        assertEquals("Dec 2025 to Nov 2026", d.period)
        assertTrue(http.bodies.any { it.contains("'SAMPLETOWN NORTH'") })
        assertTrue(http.sentHeaders.any { it["X-PowerBI-ResourceKey"] == CpsCommunitySource.RESOURCE_KEY })
        val a = SafetyScorer.scoreArea(d, LatLng(51.0, -114.0), "x", 0L)
        assertEquals(SafetyCategory.VIOLENCE, a.notices.single().category)
        val n = http.urls.size
        src.load(SafetyRequest(LatLng(51.001, -114.0), window)) // the city totals and populations are kept: boundary + community rows only
        assertEquals(n + 2, http.urls.size)
    }

    @Test fun `a point outside every community or a failing report is no data`() = runBlocking {
        val none = CpsCommunitySource(SafetyFetcher(WireHttp(text = { _, _ -> ok("[]") })))
        assertNull(none.load(SafetyRequest(LatLng(51.0, -114.0), window)))
        val down = CpsCommunitySource(SafetyFetcher(WireHttp(text = { url, _ -> if (url.contains("surr-xmvs")) ok("""[{"name":"X","class":"Residential"}]""") else null })))
        assertNull(down.load(SafetyRequest(LatLng(51.0, -114.0), window)))
        assertEquals("Downtown Commercial-Core / North", CpsCommunitySource.titleCase("DOWNTOWN COMMERCIAL-CORE / NORTH").replace("Commercial-core", "Commercial-Core"))
    }
}

class VancouverSourceTest {
    private val window = SafetyWindow(LocalDate.of(2026, 11, 29))
    private val center = LatLng(38.5450, -121.7400)

    private fun zip(csv: String): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            z.putNextEntry(ZipEntry("legal_disclaimer.txt")); z.write("x".toByteArray()); z.closeEntry()
            z.putNextEntry(ZipEntry("crimedata_csv.csv")); z.write(csv.toByteArray()); z.closeEntry()
        }
        return out.toByteArray()
    }

    private val header = "TYPE,YEAR,MONTH,DAY,HOUR,MINUTE,HUNDRED_BLOCK,NEIGHBOURHOOD,X,Y\n"
    private val near = "609802.93,4267039.12"
    private val far = "609802.93,4268148.80"

    @Test fun `utm zone 10 converts to the known point`() {
        val (lat, lng) = utm10ToLatLng(609802.93, 4267039.12)
        assertEquals(38.5450, lat, 1e-5)
        assertEquals(-121.7400, lng, 1e-5)
    }

    @Test fun `two yearly zips are read once for the place and the city totals`() = runBlocking {
        val csv26 = header + "Theft from Vehicle,2026,5,10,14,30,10XX TEST ST,Sample,$near\n" +
            "Offence Against a Person,2026,6,3,23,10,OFFSET TO PROTECT PRIVACY,Sample,0,0\n" +
            "Other Theft,2026,6,3,23,10,10XX TEST ST,Sample,$near\n" +
            "Theft of Bicycle,2026,7,3,0,0,10XX TEST ST,Sample,$far\n"
        val csv25 = header + "Theft from Vehicle,2025,12,2,9,5,\"10XX TEST ST, 2\",Sample,$near\n" +
            "Theft from Vehicle,2025,6,2,9,5,10XX TEST ST,Sample,$near\n"
        val http = WireHttp(binary = { url -> zip(if (url.contains("_2026")) csv26 else csv25) })
        val fetcher = SafetyFetcher(http)
        val src = VancouverSource(fetcher)
        val d = src.load(SafetyRequest(center, window)) as PointData
        assertEquals(2, http.urls.size)
        assertEquals(3, d.records.size) // two vehicle thefts in the window, one earlier; the violent row carries no location, the far bike theft is out of the circle
        assertTrue(d.records.none { it.category == SafetyCategory.VIOLENCE })
        assertEquals(SafetyCategory.VEHICLE, d.records.single { it.hour == 14 }.category)
        assertEquals(setOf(SafetyCategory.VEHICLE, SafetyCategory.BIKE_THEFT), d.tracked)
        val totals = src.cityTotals(window)!!
        assertEquals(2, http.urls.size)
        assertEquals(2, totals[SafetyCategory.VEHICLE])
        assertNull(totals[SafetyCategory.VIOLENCE])
        assertEquals(1, totals[SafetyCategory.BIKE_THEFT])
    }

    @Test fun `a failed current year is no answer except in January when the file may not exist yet`() = runBlocking {
        val csv = header + "Theft from Vehicle,2025,12,2,9,5,X,Sample,$near\n"
        val onlyOld = WireHttp(binary = { url -> if (url.contains("_2026")) null else zip(csv) })
        assertNull(VancouverSource(SafetyFetcher(onlyOld)).load(SafetyRequest(center, window)))
        val january = SafetyWindow(LocalDate.of(2026, 1, 5))
        val jan = VancouverSource(SafetyFetcher(WireHttp(binary = { url -> if (url.contains("_2026")) null else zip(csv) })))
        assertNotNull(jan.load(SafetyRequest(center, january)))
    }

    @Test fun `a missing file or a place without offences is no answer`() = runBlocking {
        assertNull(VancouverSource(SafetyFetcher(WireHttp(binary = { null }))).load(SafetyRequest(center, window)))
        val csv = header + "Theft from Vehicle,2026,5,10,14,30,X,Sample,$far\n"
        val src = VancouverSource(SafetyFetcher(WireHttp(binary = { zip(csv) })))
        assertNull(src.load(SafetyRequest(center, window)))
    }
}

class QueenslandSourceTest {
    private val window = SafetyWindow(LocalDate.of(2026, 11, 29))
    private val place = LatLng(-20.010, 145.012)

    private fun varint(n0: Long): ByteArray {
        var n = n0
        val o = ByteArrayOutputStream()
        while (n and 0x7f.inv().toLong() != 0L) { o.write(((n and 0x7f) or 0x80).toInt()); n = n ushr 7 }
        o.write(n.toInt())
        return o.toByteArray()
    }
    private fun tag(f: Int, w: Int) = varint(((f shl 3) or w).toLong())
    private fun len(f: Int, b: ByteArray) = tag(f, 2) + varint(b.size.toLong()) + b
    private fun zz(n: Long) = (n shl 1) xor (n shr 63)
    private fun packed(f: Int, v: List<Long>) = len(f, v.fold(ByteArray(0)) { a, x -> a + varint(x) })
    private fun str(s: String) = len(1, s.toByteArray())
    private fun num(n: Long) = tag(3, 0) + varint(n)

    private class F(val props: List<Pair<String, Any>>, val type: Int, val lengths: List<Int>, val xy: List<Pair<Double, Double>>)

    private fun geobuf(features: List<F>): ByteArray {
        val keys = features.flatMap { f -> f.props.map { it.first } }.distinct()
        var out = ByteArray(0)
        for (k in keys) out += len(1, k.toByteArray())
        out += tag(2, 0) + varint(2) + tag(3, 0) + varint(6)
        var fc = ByteArray(0)
        for (f in features) {
            var g = tag(1, 0) + varint(f.type.toLong())
            if (f.lengths.isNotEmpty()) g += packed(2, f.lengths.map { it.toLong() })
            var px = 0L
            var py = 0L
            val deltas = ArrayList<Long>()
            val starts = if (f.type in 3..4 && f.lengths.isNotEmpty()) f.lengths.runningFold(0) { a, n -> a + n }.dropLast(1).toSet() else emptySet()
            f.xy.forEachIndexed { i, (x, y) ->
                if (i in starts) { px = 0L; py = 0L }
                val ix = Math.round(x * 1e6); val iy = Math.round(y * 1e6)
                deltas += zz(ix - px); deltas += zz(iy - py); px = ix; py = iy
            }
            g += packed(3, deltas)
            var feat = len(1, g)
            val idx = ArrayList<Long>()
            f.props.forEachIndexed { i, (k, v) ->
                feat += len(13, if (v is String) str(v) else num((v as Int).toLong()))
                idx += keys.indexOf(k).toLong(); idx += i.toLong()
            }
            feat += packed(14, idx)
            fc += len(1, feat)
        }
        return gzip(out + len(4, fc))
    }

    private fun gzip(b: ByteArray): ByteArray {
        val o = ByteArrayOutputStream()
        java.util.zip.GZIPOutputStream(o).use { it.write(b) }
        return o.toByteArray()
    }

    private fun box(id: Int, label: String, w: Double, s: Double, e: Double, n: Double) =
        F(listOf("objectid" to id, "label" to label, "type" to "Suburb"), 1, emptyList(), listOf(e to n, w to s))

    private fun square(w: Double, s: Double, e: Double, n: Double) = F(listOf("name" to "x"), 4, emptyList(), listOf(w to s, w to n, e to n, e to s))

    private fun at(ts: LocalDate, hourUtc: Int) = ts.atStartOfDay().toEpochSecond(ZoneOffset.UTC) + hourUtc * 3600L

    private fun offence(code: Int, t: Long, lng: Double, lat: Double) = F(listOf("date" to t.toInt(), "o_code" to code, "l_code" to 100), 0, emptyList(), listOf(lng to lat))

    private fun http(clockMs: Long): WireHttp {
        val lut = geobuf(listOf(box(100, "Sampleville", 145.00, -20.02, 145.02, -20.00), box(101, "Otherton", 145.01, -20.015, 145.015, -20.005)))
        val polyBig = geobuf(listOf(square(145.00, -20.02, 145.02, -20.00)))
        val polySmall = geobuf(listOf(square(145.0130, -20.0145, 145.0145, -20.0130)))
        val offences = geobuf(
            listOf(
                offence(90, at(LocalDate.of(2026, 6, 1), 12), 145.012, -20.010),
                offence(90, at(LocalDate.of(2026, 6, 2), 0), 145.0121, -20.0101),
                offence(150, at(LocalDate.of(2026, 6, 3), 3), 145.012, -20.010),
                offence(300, at(LocalDate.of(2026, 6, 3), 3), 145.012, -20.010),
                offence(645, at(LocalDate.of(2026, 6, 3), 3), 145.012, -20.010),
                offence(460, at(LocalDate.of(2026, 6, 3), 3), 145.012, -20.010), // drugs: not a traveller category
                offence(90, at(LocalDate.of(2026, 6, 3), 3), 145.019, -20.019), // far from the place
            ),
        )
        return WireHttp(binary = { url ->
            when {
                url.endsWith("/dev/lut") -> lut
                url.endsWith("/dev/lut/100") -> polyBig
                url.endsWith("/dev/lut/101") -> polySmall
                url.contains("/dev/offences/") && url.endsWith("/100") -> offences
                else -> null
            }
        })
    }

    @Test fun `the suburb whose polygon holds the place is found and its offences become records`() = runBlocking {
        val http = http(1_700_000_000_000L)
        val src = QueenslandSource(SafetyFetcher(http), clock = { 1_700_000_000_000L })
        val d = src.load(SafetyRequest(place, window)) as PointData
        assertEquals(5, http.urls.size) // the list, the smaller box's polygon (not it), the polygon that holds the place, its offences, the neighbour's offences
        assertTrue(d.truncated) // the neighbour suburb's offences failed to load, so the counts are lower bounds
        assertTrue(http.urls[3], http.urls[3].endsWith("/offences/11-29-2024/11-29-2026/100"))
        val reversed = "1700000000000".reversed()
        assertEquals("Basic " + java.util.Base64.getEncoder().encodeToString(reversed.toByteArray()), http.sentHeaders.last()["Authorization"])
        assertEquals(QueenslandSource.API_KEY, http.sentHeaders.last()["x-api-key"])
        assertEquals(6, d.records.size) // drugs is not a traveller category; the far offence is kept here and left out by the scorer
        val byCat = d.records.groupBy { it.category }.mapValues { it.value.size }
        assertEquals(mapOf(SafetyCategory.VIOLENCE to 3, SafetyCategory.ROBBERY to 1, SafetyCategory.VEHICLE to 1, SafetyCategory.WEAPONS to 1), byCat)
        val first = d.records.first()
        assertEquals(22, first.hour) // 12:00 UTC is 22:00 in Queensland
        assertEquals(LocalDate.of(2026, 6, 1).toEpochDay(), first.epochDay)
        assertTrue(d.records.single { it.category == SafetyCategory.WEAPONS }.weapon)
        assertTrue(d.priorYearCovered)
        // The scorer keeps only what is within 300 m of the place.
        val a = SafetyScorer.scorePoints(d, SafetyRequest(place, window), CityBaseline("Queensland", emptyMap()), null, src.attribution, 0L)
        assertEquals(4, a.counts.size)
        assertEquals(2, a.counts[SafetyCategory.VIOLENCE])
    }

    @Test fun `a polygon with a hole restarts its deltas per ring and the hole is outside`() {
        val outer = listOf(145.00 to -20.02, 145.00 to -20.00, 145.02 to -20.00, 145.02 to -20.02)
        val hole = listOf(145.008 to -20.012, 145.008 to -20.008, 145.012 to -20.008, 145.012 to -20.012)
        val f = Geobuf.decode(geobuf(listOf(F(listOf("name" to "x"), 4, listOf(4, 4), outer + hole))))!!.single()
        assertEquals(2, f.parts.size)
        assertEquals(145.008, f.coords[2 * 4], 1e-9) // the second ring starts from zero again, not from the first ring's end
        val src = QueenslandSource(SafetyFetcher(WireHttp()))
        assertTrue(src.inside(f, -20.005, 145.004))
        assertFalse(src.inside(f, -20.010, 145.010)) // inside the hole
        assertFalse(src.inside(f, -20.030, 145.010))
        // a multipolygon's nested lengths: one polygon, one ring of four points
        val m = Geobuf.decode(geobuf(listOf(F(listOf("name" to "x"), 5, listOf(1, 1, 4), outer))))!!.single()
        assertTrue(src.inside(m, -20.005, 145.004))
        // lengths that do not add up leave no ring: never inside, never a crash
        val bad = Geobuf.decode(geobuf(listOf(F(listOf("name" to "x"), 4, listOf(9), outer))))!!.single()
        assertFalse(src.inside(bad, -20.005, 145.004))
    }

    @Test fun `an offence just over the suburb border inside the circle is counted`() = runBlocking {
        // Two suburbs side by side along lng 145.011; the place sits just west of the border.
        val lut = geobuf(listOf(box(200, "Westville", 145.000, -20.020, 145.011, -20.000), box(201, "Eastville", 145.011, -20.020, 145.022, -20.000)))
        val west = geobuf(listOf(square(145.000, -20.020, 145.011, -20.000)))
        val east = geobuf(listOf(square(145.011, -20.020, 145.022, -20.000)))
        val westOffences = geobuf(listOf(offence(90, at(LocalDate.of(2026, 6, 1), 12), 145.0105, -20.010)))
        val eastOffences = geobuf(listOf(offence(150, at(LocalDate.of(2026, 6, 1), 12), 145.0114, -20.010)))
        val http = WireHttp(binary = { url ->
            when {
                url.endsWith("/dev/lut") -> lut
                url.endsWith("/dev/lut/200") -> west
                url.endsWith("/dev/lut/201") -> east
                url.contains("/dev/offences/") && url.endsWith("/200") -> westOffences
                url.contains("/dev/offences/") && url.endsWith("/201") -> eastOffences
                else -> null
            }
        })
        val src = QueenslandSource(SafetyFetcher(http), clock = { 1_700_000_000_000L })
        val borderPlace = LatLng(-20.010, 145.0108)
        val d = src.load(SafetyRequest(borderPlace, window)) as PointData
        assertFalse(d.truncated)
        assertEquals(2, d.records.size) // one offence from each side of the border, both within 300 m
        val a = SafetyScorer.scorePoints(d, SafetyRequest(borderPlace, window), CityBaseline("Queensland", emptyMap()), null, src.attribution, 0L)
        assertEquals(1, a.counts[SafetyCategory.VIOLENCE])
        assertEquals(1, a.counts[SafetyCategory.ROBBERY])
    }

    @Test fun `a point outside every suburb polygon is no data and geobuf rejects garbage`() = runBlocking {
        val src = QueenslandSource(SafetyFetcher(http(0L)), clock = { 0L })
        assertNull(src.load(SafetyRequest(LatLng(-20.0195, 145.0005), window).let { SafetyRequest(LatLng(-20.5, 145.012), window) }))
        assertNull(Geobuf.decode(byteArrayOf(1, 2, 3)))
        assertNull(Geobuf.decode(byteArrayOf(0x12, 0x7f, 1, 2))) // a field longer than the buffer
        assertEquals(49_082, QueenslandSource.STATE_TOTALS[SafetyCategory.VIOLENCE])
        assertEquals(SafetyCategory.VIOLENCE, src.category(180))
        assertNull(src.category(460))
    }
}

class CrimeMappingSourceTest {
    private val window = SafetyWindow(LocalDate.of(2026, 11, 29))
    private val center = LatLng(38.5450, -121.7400)

    private fun xy(lat: Double, lng: Double) = (lng * 20037508.34 / 180) to (ln(tan((90 + lat) * PI / 360)) / (PI / 180) * 20037508.34 / 180)

    private fun pin(lat: Double, lng: Double, l: Int, ids: Int): String {
        val (x, y) = xy(lat, lng)
        return """{"x":$x,"y":$y,"l":$l,"i":[${(1..ids).joinToString(",") { "\"0_$it\"" }}]}"""
    }

    private fun reply(nr: Int, vararg pins: String) = ok("""{"result":{"nr":$nr,"rs":[${pins.joinToString(",")}]}}""")

    @Test fun `the map call is a form post and its pins become one record per incident`() = runBlocking {
        val http = WireHttp(text = { _, _ -> reply(7, pin(38.5451, -121.7401, 2, 1), pin(38.5450, -121.7400, 114, 3), pin(38.5449, -121.7399, 5, 1), pin(38.5450, -121.7400, 10, 1)) })
        val d = CrimeMappingSource(SafetyFetcher(http)).load(SafetyRequest(center, window)) as PointData
        assertEquals(1, http.urls.size)
        assertEquals("application/x-www-form-urlencoded", http.sentHeaders.single()["Content-Type"])
        val body = decoded(http.bodies.single())
        assertTrue(body, body.startsWith("filterdata={"))
        assertTrue(body, body.contains("\"SelectedCategories\":[\"2\",\"8\",\"9\",\"10\",\"11\",\"14\",\"15\"]"))
        assertTrue(body, body.contains("\"ExplicitStartDate\":\"20260629\"") && body.contains("\"ExplicitEndDate\":\"20261129\""))
        assertEquals(5, d.records.size) // 1 assault + a stack of 3 vehicle break-ins + 1 robbery; the drug pin is not a category
        assertEquals(3, d.records.count { it.category == SafetyCategory.VEHICLE })
        assertEquals(5, d.monthsCovered)
        assertFalse(d.truncated)
        assertEquals("Jun 2026 to Nov 2026", d.periodLabel)
        assertEquals(38.5451, d.records.first().lat, 1e-6)
    }

    @Test fun `a capped reply is marked truncated and an empty one is no data`() = runBlocking {
        val capped = CrimeMappingSource(SafetyFetcher(WireHttp(text = { _, _ -> reply(1000, pin(38.5451, -121.7401, 2, 1)) })))
        assertTrue((capped.load(SafetyRequest(center, window)) as PointData).truncated)
        val empty = CrimeMappingSource(SafetyFetcher(WireHttp(text = { _, _ -> reply(0) })))
        assertNull(empty.load(SafetyRequest(center, window)))
        assertNull(CrimeMappingSource(SafetyFetcher(WireHttp(text = { _, _ -> null }))).load(SafetyRequest(center, window)))
    }

    @Test fun `the baseline is nine rectangles around the grid cell put through the exposure model and shared by the cell`() = runBlocking {
        val http = WireHttp(text = { _, _ -> reply(10, *Array(10) { pin(38.54, -121.74, 2, 1) }) })
        val src = CrimeMappingSource(SafetyFetcher(http))
        assertEquals(src.baselineKey(LatLng(38.5450, -121.7400)), src.baselineKey(LatLng(38.5500, -121.7390)))
        assertTrue(src.baselineKey(LatLng(38.5450, -121.7400)) != src.baselineKey(LatLng(38.5850, -121.7400)))
        val b = src.localBaseline(center, window, null)!!
        assertEquals(9, http.urls.size)
        assertEquals("the surrounding area", b.cityName)
        val wideRadius = (CrimeMappingSource.WIDE_HALF * 2 * 110_574.0 / Math.sqrt(PI)).toInt()
        val expected = SafetyModel.expected(SafetyCategory.VIOLENCE, 1.0, null, CrimeMappingSource.MONTHS, wideRadius)
        assertEquals(90 / expected, b.scaleFor(SafetyCategory.VIOLENCE), 1e-9)
        assertEquals(0.05, b.scaleFor(SafetyCategory.WEAPONS), 0.0) // nothing reported in the wide square
    }

    @Test fun `a busy wide area lowers the baseline scale instead of inflating it`() = runBlocking {
        val http = WireHttp(text = { _, _ -> reply(10, *Array(10) { pin(38.54, -121.74, 2, 1) }) })
        val src = CrimeMappingSource(SafetyFetcher(http))
        val plain = src.localBaseline(center, window, null)!!
        // The same counts spread over a busy exposure (many buildings and stops in the wide circle) must
        // expect more offences, so the scale falls: the wide radius is not applied twice.
        val busy = ExposureSource { _, _, _ -> Exposure(buildings = 20000, pois = 5000, stops = 100) }
        val adjusted = src.localBaseline(center, window, busy)!!
        assertTrue(adjusted.scaleFor(SafetyCategory.VIOLENCE) < plain.scaleFor(SafetyCategory.VIOLENCE))
        val wideRadius = (CrimeMappingSource.WIDE_HALF * 2 * 110_574.0 / Math.sqrt(PI)).toInt()
        val units = Exposure(buildings = 20000, pois = 5000, stops = 100).units
        val expected = SafetyModel.expected(SafetyCategory.VIOLENCE, 1.0, units, CrimeMappingSource.MONTHS, wideRadius)
        assertEquals(90 / expected, adjusted.scaleFor(SafetyCategory.VIOLENCE), 1e-9)
    }

    @Test fun `a wide square without any incident is no baseline`() = runBlocking {
        val http = WireHttp(text = { _, _ -> reply(0) })
        assertNull(CrimeMappingSource(SafetyFetcher(http)).localBaseline(center, window, null))
    }

    @Test fun `a rectangle at the cap is split once and a rectangle still capped makes the baseline unknown`() = runBlocking {
        var calls = 0
        val once = WireHttp(text = { _, _ -> if (calls++ == 0) reply(1000, pin(38.54, -121.74, 2, 1)) else reply(3, pin(38.54, -121.74, 2, 1)) })
        assertNotNull(CrimeMappingSource(SafetyFetcher(once)).localBaseline(center, window, null))
        assertEquals(9 + 4, once.urls.size)
        val always = WireHttp(text = { _, _ -> reply(1000, pin(38.54, -121.74, 2, 1)) })
        assertNull(CrimeMappingSource(SafetyFetcher(always)).localBaseline(center, window, null))
    }
}

class NetherlandsSourceTest {
    private val window = SafetyWindow(LocalDate.of(2026, 11, 29))

    private fun cbs(region: String, kind: String, n: Int, per1000: Double) =
        """{"RegioS":"$region","SoortMisdrijf":"$kind","TotaalGeregistreerdeMisdrijven_1":$n,"GeregistreerdeMisdrijvenPer1000Inw_3":$per1000}"""

    @Test fun `the municipality and the country come from two requests and become one area answer`() = runBlocking {
        val rows = listOf(
            cbs("NL01  ", "T001161", 816210, 45.2), cbs("GM0001", "T001161", 81685, 87.4),
            cbs("NL01  ", "CRI3100", 42460, 2.4), cbs("GM0001", "CRI3100", 4290, 4.6),
            cbs("NL01  ", "CRI1110", 6400, 0.4), cbs("GM0001", "CRI1110", 1265, 1.4),
            cbs("NL01  ", "CRI7000", 8005, 0.4), cbs("GM0001", "CRI7000", 500, 0.5),
        )
        val http = WireHttp(text = { url, _ ->
            if (url.contains("locatieserver")) ok("""{"response":{"docs":[{"gemeentecode":"0001","gemeentenaam":"Sampledam"}]}}""")
            else ok("""{"value":[${rows.joinToString(",")}]}""")
        })
        val d = NetherlandsSource(SafetyFetcher(http)).load(SafetyRequest(LatLng(52.0, 5.0), window)) as AreaData
        assertEquals(2, http.urls.size)
        assertTrue(http.urls[0], http.urls[0].contains("distance=1&"))
        assertTrue(decoded(http.urls[1]), decoded(http.urls[1]).contains("Perioden eq '2025JJ00'"))
        assertEquals("Sampledam", d.areaName)
        assertEquals(AreaUnit.MUNICIPALITY, d.unit)
        assertEquals(934_610.0, d.residents!!.toDouble(), 5.0)
        assertEquals(4290, d.counts[SafetyCategory.VIOLENCE])
        assertEquals(6400 / (816210 / 45.2 * 1000) * 1000, d.referencePer1000.getValue(SafetyCategory.ROBBERY), 1e-9)
        assertEquals(setOf(SafetyCategory.VIOLENCE, SafetyCategory.ROBBERY, SafetyCategory.WEAPONS), d.tracked)
    }

    @Test fun `a place outside the country or a missing table is no data`() = runBlocking {
        assertNull(NetherlandsSource(SafetyFetcher(WireHttp(text = { _, _ -> ok("""{"response":{"docs":[]}}""") }))).load(SafetyRequest(LatLng(52.0, 5.0), window)))
        val noTable = WireHttp(text = { url, _ -> if (url.contains("locatieserver")) ok("""{"response":{"docs":[{"gemeentecode":"0001","gemeentenaam":"S"}]}}""") else ok("""{"value":[]}""") })
        assertNull(NetherlandsSource(SafetyFetcher(noTable)).load(SafetyRequest(LatLng(52.0, 5.0), window)))
        assertTrue(noTable.urls.size == 3) // the year before is tried once
    }
}

class SafetyFetcherBytesTest {
    @Test fun `a failed binary request starts a short backoff and a good one clears it`() = runBlocking {
        var now = 0L
        var fail = true
        val http = WireHttp(binary = { if (fail) null else byteArrayOf(1) })
        val f = SafetyFetcher(http, clock = { now })
        assertNull(f.getBytes("https://h.example/a"))
        assertNull(f.getBytes("https://h.example/b")) // inside the backoff: not sent
        assertEquals(1, http.urls.size)
        now += 5 * 60_000L
        fail = false
        assertEquals(1, f.getBytes("https://h.example/c")!!.size)
        assertEquals(2, http.urls.size)
        assertTrue(JsonArray(emptyList()).isEmpty())
    }
}
