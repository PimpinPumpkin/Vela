package app.vela.core.safety

import app.vela.core.model.LatLng
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.nio.charset.Charset

/** Asia-Pacific sources: each saved real reply parses to the expected counts, garbage gives no data. */
class SafetyAsiaPacificTest {
    private val window = SafetyWindow(LocalDate.of(2026, 11, 30))

    private fun fixture(name: String): ByteArray =
        (SafetyAsiaPacificTest::class.java.getResourceAsStream("/safety/$name") ?: error("missing fixture $name")).readBytes()

    private fun str(name: String): String = fixture(name).toString(Charsets.UTF_8)

    private fun strSjis(name: String): String = fixture(name).toString(Charset.forName("Windows-31J"))

    private fun req(lat: Double, lng: Double) = SafetyRequest(LatLng(lat, lng), window)

    // ---- NSW BOCSAR ----

    @Test fun `nsw slice parses three LGAs and sydney maps to traveller categories`() {
        val rows = ApacXlsx.sheetRows(fixture("nsw_bocsar_lga.xlsx"))
        assertTrue(rows.size > 180)
        val src = NswBocsSource(SafetyFetcher(FakeHttp { null }))
        val d = src.parse(rows, "SYDNEY") as AreaData
        assertEquals("Sydney", d.areaName)
        assertEquals(AreaUnit.MUNICIPALITY, d.unit)
        assertTrue(d.counts.getValue(SafetyCategory.VIOLENCE) > 5000)
        assertTrue(d.counts.getValue(SafetyCategory.ROBBERY) >= 1)
        assertTrue(d.counts.getValue(SafetyCategory.VEHICLE) >= 1)
        assertTrue((d.residents ?: 0) > 200_000)
        assertTrue((d.referencePer1000.getValue(SafetyCategory.VIOLENCE)) > 0)
        assertEquals("the New South Wales rate", d.referenceName)
        // Byron is a separate LGA with its own smaller counts.
        val b = src.parse(rows, "BYRON") as AreaData
        assertEquals("Byron", b.areaName)
        assertTrue(b.counts.getValue(SafetyCategory.VIOLENCE) < d.counts.getValue(SafetyCategory.VIOLENCE))
    }

    @Test fun `nsw lookup url asks layer 8 and garbage gives no data`() {
        val src = NswBocsSource(SafetyFetcher(FakeHttp { null }))
        val q = src.lgaUrl(-33.8688, 151.2093)
        assertTrue(q, q.contains("FeatureServer/8/query") && q.contains("lganame"))
        assertNull(src.parse(emptyList(), "SYDNEY"))
        assertNull(src.parse(ApacXlsx.sheetRows("not a zip".toByteArray()), "SYDNEY"))
    }

    @Test fun `nsw answers sydney through the repository`() = runBlocking {
        val xlsx = fixture("nsw_bocsar_lga.xlsx")
        val lga = str("nsw_lga_sydney.json")
        val wire = WireHttp(text = { url, _ -> if (url.contains("FeatureServer/8")) ok(lga) else null }, binary = { xlsx })
        val repo = SafetyRepository(SafetySources.default(SafetyFetcher(wire)), today = { LocalDate.of(2026, 11, 30) })
        // sp-crimefine2-1202: a Greater Sydney point now answers at suburb level (FineLevels2), which replaces the area level there by design, so the
        // area-level (LGA workbook) source is pinned at a regional New South Wales point that no Sydney suburb outline holds (Orange). The mocked
        // lookup answers the same LGA for any point, so the figures read are the ones the old Sydney assertion pinned.
        val sydney = repo.assess(LatLng(-33.8688, 151.2093))!!
        assertEquals("nsw-bocsar-suburb", sydney.sourceId)
        assertEquals("suburb level", sydney.tierLabel)
        val regional = repo.assess(LatLng(-33.2835, 149.1012))!!
        assertEquals("nsw-bocsar", regional.sourceId)
        assertTrue(regional.counts.getValue(SafetyCategory.VIOLENCE) > 5000)
    }

    @Test fun `nsw box holds sydney but the tasman sea point 270km east is outside`() {
        assertEquals("nsw", SafetyProfiles.at(LatLng(-33.8688, 151.2093))!!.id)
        assertTrue(SafetyProfiles.at(LatLng(-33.87, 154.0))?.id != "nsw")
    }

    // ---- Tokyo MPD ----

    @Test fun `tokyo slice sums chome rows to wards with residents`() {
        val src = TokyoMpdSource(SafetyFetcher(FakeHttp { null }))
        val crime = src.parseCsv(strSjis("tokyo_mpd_r7.csv"))
        assertEquals("市区町丁", crime[0][0])
        assertTrue(crime.size >= 10)
        val pop = HashMap<String, Int>()
        for ((i, line) in str("tokyo_pop_2026.csv").lineSequence().filter { it.isNotBlank() }.withIndex()) {
            if (i == 0) continue
            val p = line.split(",")
            if (p[2] != "総数" && p[2] != "区部") pop[p[2]] = p[4].replace(",", "").toInt()
        }
        val d = src.parse(crime, pop, "千代田区") as AreaData
        assertEquals("千代田区", d.areaName)
        assertEquals(69139, d.residents)
        assertTrue(d.counts.keys.size >= 2)
        assertTrue(d.counts.getValue(SafetyCategory.VIOLENCE) > 0)
        assertEquals("the Tokyo rate", d.referenceName)
        assertEquals("2025", d.period)
        assertEquals("千代田区", src.wardOf("千代田区飯田橋１丁目"))
        assertNull(src.wardOf(""))
    }

    @Test fun `tokyo malformed csv gives no data`() {
        val src = TokyoMpdSource(SafetyFetcher(FakeHttp { null }))
        assertNull(src.parse(listOf(listOf("a", "b")), mapOf("千代田区" to 1), "千代田区"))
        assertTrue(src.parseCsv("").isEmpty())
    }

    @Test fun `tokyo box holds shinjuku station but not osaka`() {
        assertEquals("tokyo", SafetyProfiles.at(LatLng(35.6895, 139.6917))!!.id)
        assertTrue(SafetyProfiles.at(LatLng(34.6937, 135.5023))?.id != "tokyo")
    }

    // ---- Israel ----

    @Test fun `israel count reply parses and hebrew names match loosely`() {
        val src = IsraelPoliceSource(SafetyFetcher(FakeHttp { null }))
        assertEquals(62, src.countOf(str("il_count_ta702.json")))
        assertNull(src.countOf("garbage"))
        assertNull(src.countOf(null))
        assertEquals("תלאביביפו", Nominatim.loose("תל־אביב–יפו"))
        assertEquals(Nominatim.loose("תל אביב -יפו"), Nominatim.loose("תל־אביב–יפו"))
        val addr = Nominatim.address(str("nominatim_telaviv_he.json"))!!
        assertEquals("תל־אביב–יפו", addr.s("city"))
    }

    @Test fun `israel loads tel aviv counts with residents through fakes`() = runBlocking {
        val nomin = str("nominatim_telaviv_he.json")
        val count = str("il_count_ta702.json")
        val census = """{"result":{"records":[{"LocalityCode":5000,"LocNameHeb":"תל אביב -יפו","Total_Population":"492,872"}]}}"""
        val http = FakeHttp { url ->
            when {
                url.contains("nominatim") -> ok(nomin)
                url.contains("38207cf8") -> ok(census)
                url.contains("%22StatisticTypeKod%22%3A702") -> ok(count)
                url.contains("datastore_search") -> ok("""{"result":{"total":0,"records":[]}}""")
                else -> null
            }
        }
        val src = IsraelPoliceSource(SafetyFetcher(http))
        val d = src.load(req(32.0853, 34.7818)) as AreaData
        assertEquals(492_872, d.residents)
        assertEquals(62, d.counts.getValue(SafetyCategory.ROBBERY))
        assertEquals("the Israeli national rate", d.referenceName)
        assertTrue(d.referencePer1000.getValue(SafetyCategory.ROBBERY) > 0)
    }

    @Test fun `israel box holds tel aviv but not cairo`() {
        assertEquals("israel", SafetyProfiles.at(LatLng(32.0853, 34.7818))!!.id)
        assertTrue(SafetyProfiles.at(LatLng(30.0444, 31.2357))?.id != "israel")
    }

    // ---- Hong Kong ----

    @Test fun `hk pif parses territory counts and derives residents`() {
        val src = HkPifSource(SafetyFetcher(FakeHttp { null }))
        val d = src.parse(str("hk_pif_2024.json")) as AreaData
        assertEquals("Hong Kong", d.areaName)
        assertEquals(10_485, d.counts.getValue(SafetyCategory.VIOLENCE))
        assertEquals(90, d.counts.getValue(SafetyCategory.ROBBERY))
        assertEquals(540, d.counts.getValue(SafetyCategory.THEFT_PERSON))
        assertEquals(389, d.counts.getValue(SafetyCategory.VEHICLE))
        assertTrue((d.residents ?: 0) > 7_000_000)
        assertEquals("2024", d.period)
        assertNull(src.parse("{}"))
        assertNull(src.parse("garbage"))
    }

    @Test fun `hk box holds central but not taipei`() {
        assertEquals("hongkong", SafetyProfiles.at(LatLng(22.2819, 114.1589))!!.id)
        assertTrue(SafetyProfiles.at(LatLng(25.0330, 121.5654))?.id != "hongkong")
    }

    @Test fun `the new places have a wired source each`() {
        val sources = SafetySources.default(SafetyFetcher(FakeHttp { null }))
        assertNotNull(sources["nsw-bocsar"])
        assertNotNull(sources["tokyo-mpd"])
        assertNotNull(sources["il-police"])
        assertNotNull(sources["hk-pif"])
    }
}
