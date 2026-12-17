package app.vela.core.safety

import app.vela.core.model.LatLng
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Review fixes: one regression test per fixed point. */
class SafetyApacFix1130Test {
    private val window = SafetyWindow(LocalDate.of(2026, 11, 30))

    private fun fixture(name: String): ByteArray =
        (SafetyApacFix1130Test::class.java.getResourceAsStream("/safety/$name") ?: error("missing fixture $name")).readBytes()

    private fun str(name: String): String = fixture(name).toString(Charsets.UTF_8)

    private fun req(lat: Double, lng: Double) = SafetyRequest(LatLng(lat, lng), window)

    /** Header-aware fake: dispatches on Accept-Language as well as the URL. */
    private class HdrHttp(
        val fn: (url: String, headers: Map<String, String>) -> SafetyReply?,
        val bytes: (url: String) -> ByteArray? = { null },
    ) : SafetyHttp {
        override suspend fun get(url: String, headers: Map<String, String>, body: String?): SafetyReply? = fn(url, headers)
        override suspend fun getBytes(url: String, headers: Map<String, String>): ByteArray? = bytes(url)
    }

    // R1: Nominatim reverse needs &lon= (MapWeather precedent); &lng= gets HTTP 400.
    @Test fun `r1 nominatim url uses lon`() {
        val u = Nominatim.url(35.68156, 139.767201, "ja")
        assertTrue(u.contains("&lon="))
        assertFalse(u.contains("&lng="))
    }

    // R2: one population estimate per LGA, not one per (LGA, offence) row.
    @Test fun `r2 nsw national residents counted once per lga`() {
        val header = listOf("LGA", "Offence", "Jul25-Jun26", "Rate per 100,000 population")
        val rows = listOf(
            listOf(), listOf(), header,
            listOf("Testville", "Robbery", "100", "500.0"),
            listOf("Testville", "Assault", "200", "1000.0"),
        )
        val d = NswBocsSource(SafetyFetcher(FakeHttp { null })).parse(rows, "TESTVILLE") as AreaData
        assertEquals(20_000, d.residents)
        assertEquals(5.0, d.referencePer1000.getValue(SafetyCategory.ROBBERY), 0.001)
    }

    // R3+R8: a failed count type drops its category (never 0); surviving zero categories stay tracked.
    @Test fun `r3 israel null type drops its category`() = runBlocking {
        val nomin = str("nominatim_telaviv_he.json")
        val census = """{"result":{"records":[{"LocalityCode":5000,"LocNameHeb":"תל אביב -יפו","Total_Population":"100,000"}]}}"""
        val http = FakeHttp { url ->
            when {
                url.contains("nominatim") -> ok(nomin)
                url.contains("38207cf8") -> ok(census)
                url.contains("StatisticTypeKod%22%3A701") -> null
                url.contains("datastore_search") -> ok("""{"result":{"total":0,"records":[]}}""")
                else -> null
            }
        }
        val d = IsraelPoliceSource(SafetyFetcher(http)).load(req(32.0853, 34.7818)) as AreaData
        assertFalse(d.tracked.contains(SafetyCategory.ROBBERY))
        assertTrue(d.tracked.contains(SafetyCategory.VIOLENCE))
        assertEquals(0, d.counts.getValue(SafetyCategory.VIOLENCE))
    }

    // R4: 村 inside a city name (東村山市, 武蔵村山市, 羽村市) must not end the match; Nishitama county strips.
    @Test fun `r4 tokyo murayama cities resolve`() {
        val src = TokyoMpdSource(SafetyFetcher(FakeHttp { null }))
        val pop = mapOf("東村山市" to 150_000, "武蔵村山市" to 70_000, "羽村市" to 55_000, "千代田区" to 69_000, "奥多摩町" to 5_000)
        assertEquals("東村山市", src.wardOf("東村山市本町1丁目", pop))
        assertEquals("武蔵村山市", src.wardOf("武蔵村山市岸1丁目", pop))
        assertEquals("羽村市", src.wardOf("羽村市栄町1丁目", pop))
        assertEquals("奥多摩町", src.wardOf("西多摩郡奥多摩町氷川", pop))
        assertEquals("東村山市", src.wardOf("東村山市本町1丁目"))
        assertEquals("千代田区", src.wardOf("千代田区飯田橋1丁目"))
        assertNull(src.wardOf(""))
    }

    // R5 Tokyo: the notice name is the English lookup, never the Japanese ward.
    @Test fun `r5 tokyo uses english display name`() = runBlocking {
        val crime = fixture("tokyo_mpd_r7.csv")
        val popCsv = str("tokyo_pop_2026.csv")
        val ja = str("nominatim_tokyo_ja.json")
        val en = """{"address":{"city":"Chiyoda","country":"Japan","country_code":"jp"}}"""
        val http = HdrHttp(fn = { url, headers ->
            when {
                url.contains("nominatim") -> ok(if (headers["Accept-Language"] == "en") en else ja)
                url.contains("toukei.metro") -> ok(popCsv)
                else -> null
            }
        }, bytes = { crime })
        val d = TokyoMpdSource(SafetyFetcher(http)).load(req(35.6812, 139.7671)) as AreaData
        assertEquals("Chiyoda", d.areaName)
    }

    // R5 Israel: the notice name is the English lookup, never the Hebrew city.
    @Test fun `r5 israel uses english display name`() = runBlocking {
        val he = str("nominatim_telaviv_he.json")
        val en = """{"address":{"city":"Tel-Aviv","country":"Israel","country_code":"il"}}"""
        val census = """{"result":{"records":[{"LocalityCode":5000,"LocNameHeb":"תל אביב -יפו","Total_Population":"492,872"}]}}"""
        val count = str("il_count_ta702.json")
        val http = HdrHttp(fn = { url, headers ->
            when {
                url.contains("nominatim") -> ok(if (headers["Accept-Language"] == "en") en else he)
                url.contains("38207cf8") -> ok(census)
                url.contains("%22StatisticTypeKod%22%3A702") -> ok(count)
                url.contains("datastore_search") -> ok("""{"result":{"total":0,"records":[]}}""")
                else -> null
            }
        })
        val d = IsraelPoliceSource(SafetyFetcher(http)).load(req(32.0853, 34.7818)) as AreaData
        assertEquals("Tel Aviv - Yafo", d.areaName) // the name is now the bundled CBS English name by locality code, not the geocoder's
        assertEquals(62, d.counts.getValue(SafetyCategory.ROBBERY))
    }

    // R6: the territory source answers Central but not Futian/Shenzhen.
    @Test fun `r6 hk load answers central but not futian`() = runBlocking {
        val pif = str("hk_pif_2024.json")
        val hk = """{"address":{"city":"Hong Kong","region":"Hong Kong","ISO3166-2-lvl3":"CN-HK","country":"China","country_code":"cn"}}"""
        val sz = """{"address":{"city":"Futian District","state":"Guangdong","ISO3166-2-lvl4":"CN-GD","country":"China","country_code":"cn"}}"""
        val http = HdrHttp(fn = { url, _ ->
            when {
                url.contains("nominatim") && url.contains("22.281900") -> ok(hk)
                url.contains("nominatim") -> ok(sz)
                url.contains("police-in-figures") -> ok(pif)
                else -> null
            }
        })
        val src = HkPifSource(SafetyFetcher(http))
        assertNotNull(src.load(req(22.2819, 114.1589)))
        assertNull(src.load(req(22.543, 114.058)))
        assertTrue(src.isHongKong(Nominatim.address(hk)!!))
        assertFalse(src.isHongKong(Nominatim.address(sz)!!))
    }

    // R7: double division for residents; summary rows win even when a sub-item comes first.
    @Test fun `r7 hk parse residents and summary rows`() {
        val src = HkPifSource(SafetyFetcher(FakeHttp { null }))
        val d = src.parse(str("hk_pif_2024.json")) as AreaData
        assertTrue((d.residents ?: 0) != 7_500_000)
        assertTrue((d.residents ?: 0) in 7_525_000..7_526_000)
        val reordered = """{"2024":{
            "1":{"Sub-cat EN":"Overall crime","Count":"94 747"},
            "2":{"Sub-cat EN":"Overall crime","Item EN":"Overall crime per 100 000 population","Count":"1 259"},
            "3":{"Sub-cat EN":"Violent crime","Item EN":"Detection rate (%)","Count":"51.7"},
            "4":{"Sub-cat EN":"Violent crime","Count":"10 485"},
            "5":{"Sub-cat EN":"Robbery","Item EN":"Bank robbery","Count":"2"},
            "6":{"Sub-cat EN":"Robbery","Count":"90"},
            "7":{"Sub-cat EN":"Theft","Item EN":"Pickpocketing","Count":"476"},
            "8":{"Sub-cat EN":"Theft","Item EN":"Snatching","Count":"64"},
            "9":{"Sub-cat EN":"Theft","Item EN":"Missing motor vehicles","Count":"389"}}}"""
        val e = src.parse(reordered) as AreaData
        assertEquals(10_485, e.counts.getValue(SafetyCategory.VIOLENCE))
        assertEquals(90, e.counts.getValue(SafetyCategory.ROBBERY))
    }

    // R8 NSW: a published-zero category in the wanted LGA is tracked as 0.
    @Test fun `r8 nsw zero counts stay tracked`() {
        val header = listOf("LGA", "Offence", "Jul25-Jun26", "Rate per 100,000 population")
        val rows = listOf(
            listOf(), listOf(), header,
            listOf("Wantville", "Robbery", "100", "500.0"),
            listOf("Wantville", "Possession of weapons", "0", "0"),
            listOf("Otherville", "Possession of weapons", "50", "250.0"),
            listOf("Otherville", "Robbery", "10", "500.0"),
        )
        val d = NswBocsSource(SafetyFetcher(FakeHttp { null })).parse(rows, "WANTVILLE") as AreaData
        assertEquals(0, d.counts.getValue(SafetyCategory.WEAPONS))
        assertTrue(d.tracked.contains(SafetyCategory.WEAPONS))
    }

    // R8 Tokyo: a ward-zero category measured across Tokyo is tracked as 0.
    @Test fun `r8 tokyo zero counts stay tracked`() {
        val src = TokyoMpdSource(SafetyFetcher(FakeHttp { null }))
        val header = listOf("市区町丁", "凶悪犯強盗", "粗暴犯暴行", "非侵入窃盗自動車盗", "粗暴犯凶器準備集合")
        val crime = listOf(
            header,
            listOf("千代田区飯田橋1丁目", "5", "3", "2", "0"),
            listOf("新宿区新宿1丁目", "1", "1", "1", "4"),
        )
        val pop = mapOf("千代田区" to 69_000, "新宿区" to 355_000)
        val d = src.parse(crime, pop, "千代田区") as AreaData
        assertEquals(0, d.counts.getValue(SafetyCategory.WEAPONS))
        assertTrue(d.tracked.contains(SafetyCategory.WEAPONS))
    }

    // R9: rich-text shared strings, empty si, formula cells, exact sheet1 even when sheet2 is first.
    @Test fun `r9 xlsx rich text formula sheet1`() {
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { z ->
            z.putNextEntry(ZipEntry("xl/sharedStrings.xml"))
            z.write("""<?xml version="1.0" encoding="UTF-8"?><sst count="3" uniqueCount="3"><si><r><rPr/><t>A</t></r><r><rPr/><t>B</t></r></si><si><t/></si><si><t>C</t></si></sst>""".toByteArray(Charsets.UTF_8))
            z.closeEntry()
            z.putNextEntry(ZipEntry("xl/worksheets/sheet2.xml"))
            z.write("""<worksheet><sheetData><row r="1"><c r="A1"><v>7</v></c></row></sheetData></worksheet>""".toByteArray(Charsets.UTF_8))
            z.closeEntry()
            z.putNextEntry(ZipEntry("xl/worksheets/sheet1.xml"))
            z.write("""<worksheet><sheetData><row r="1"><c r="A1"><f>SUM(B1:B2)</f><v>42</v></c><c r="B1" t="s"><v>2</v></c></row></sheetData></worksheet>""".toByteArray(Charsets.UTF_8))
            z.closeEntry()
        }
        val bytes = bos.toByteArray()
        assertEquals(listOf("AB", "", "C"), ApacXlsx.strings(bytes))
        assertEquals(listOf(listOf("42", "C")), ApacXlsx.sheetRows(bytes))
    }

    // Northern NSW towns route to nsw; Queensland cities do not.
    @Test fun `r10 byron and tweed route to nsw`() {
        assertEquals("nsw", SafetyProfiles.at(LatLng(-28.64, 153.61))!!.id)
        assertEquals("nsw", SafetyProfiles.at(LatLng(-28.18, 153.54))!!.id)
        assertEquals(null, SafetyProfiles.at(LatLng(-27.99, 153.53))?.id)
        assertEquals(null, SafetyProfiles.at(LatLng(-27.47, 153.03))?.id)
        assertEquals(null, SafetyProfiles.at(LatLng(-28.55, 150.31))?.id) // Goondiwindi, on the Queensland side of the border
    }
}
