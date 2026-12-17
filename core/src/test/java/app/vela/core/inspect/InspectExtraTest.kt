package app.vela.core.inspect

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.charset.Charset
import java.util.zip.GZIPOutputStream

/** Charset decoding, the POST searches (Tennessee, India), the Czech closure register and the Korean hygiene grades; replies are trimmed real ones (2026-11-30). */
class InspectExtraTest {
    private fun bytes(name: String) = javaClass.getResource("/inspect/$name")!!.readBytes()
    private fun text(name: String) = String(bytes(name), Charsets.UTF_8)

    // ---- charsets

    @Test fun aShiftJisPageDecodesFromItsMetaTag() {
        val s = decodeBody(bytes("tokyo_kouhyou_sjis.html"), null)
        assertTrue(s.contains("食品衛生法違反者等の公表"))
        assertTrue(s.contains("飲食店営業施設等に対する不利益処分等"))
        assertTrue(s.contains("現在、お知らせする情報はありません"))
    }

    @Test fun theHeaderCharsetWinsOverTheMetaTag() {
        val raw = "<meta charset=\"utf-8\">한국어".toByteArray(Charset.forName("EUC-KR"))
        assertTrue(decodeBody(raw, Charset.forName("EUC-KR")).contains("한국어"))
        assertTrue(decodeBody(raw, null).contains("한국어").not())
    }

    @Test fun everyCodePageTheBriefNamesRoundTrips() {
        val cases = mapOf("Shift_JIS" to "東京都の公表", "EUC-KR" to "서울특별시 위생등급", "GBK" to "北京市食品安全", "windows-1251" to "Москва ресторан", "windows-1250" to "Praha Žižkov")
        for ((cs, s) in cases) {
            val raw = "<html><head><meta http-equiv=\"Content-Type\" content=\"text/html; charset=$cs\"></head><body>$s</body></html>".toByteArray(Charset.forName(cs))
            assertTrue(cs, decodeBody(raw, null).contains(s))
        }
    }

    @Test fun anUnknownCharsetFallsBackToUtf8() {
        assertEquals("héllo", decodeBody("héllo".toByteArray(Charsets.UTF_8), null))
        assertTrue(decodeBody("<meta charset=nonsense-9>é".toByteArray(Charsets.UTF_8), null).endsWith("é"))
    }

    @Test fun entitiesAndTagsReadAsText() {
        assertEquals("Raná 28, 439 24 Raná & Co", htmlText("<span>Ran&#225; 28, 439 24 Ran&#x00E1;</span> &amp;&nbsp;Co"))
    }

    // ---- Tennessee

    private val tn = TennesseeSource(InspectionHttp { null }) { "2026-12-01" }

    @Test fun tennesseeSearchBodyCarriesTheTerm() {
        assertEquals("""{"task":"searchInspections","data":{"path":"tennessee","searchStr":"New York Pizza Depot"}}""", tn.searchBody("New York Pizza Depot"))
    }

    @Test fun tennesseeScoresBecomeBands() {
        val list = tn.parse(Json.parseToJsonElement(text("tn_pizza.json")))
        assertEquals(2, list.size)
        val r = list.first { it.first.name == "New York Pizza Depot" }.second
        assertEquals(InspectionStatus.PASS, r.status)
        assertEquals("Score 99", r.headline)
        assertEquals("2026-06-16", r.lastDate)
        assertEquals("RESULT", r.kind)
    }

    @Test fun tennesseeNeedsAFormTransport() = runBlocking {
        assertNull(tn.lookup("New York Pizza Depot", "1962 Ft. Campbell Blvd., Clarksville", 36.58, -87.33))
    }

    private class Both(val reply: String, val log: MutableList<String>) : InspectionHttp, InspectionForm {
        override suspend fun get(url: String): String? { log.add(url); return reply }
        override suspend fun post(url: String, body: String, contentType: String): String? { log.add("$url $contentType $body"); return reply }
    }

    @Test fun tennesseeEndToEnd() = runBlocking {
        val log = ArrayList<String>()
        val s = TennesseeSource(Both(text("tn_pizza.json"), log)) { "2026-12-01" }
        val r = s.lookup("New York Pizza Depot", "1962 Ft. Campbell Blvd., Clarksville, TN 37042", 36.58, -87.33)!!
        assertEquals("Score 99", r.headline)
        assertEquals(1, log.size)
        assertTrue(log[0].startsWith("https://inspections.myhealthdepartment.com/ application/json "))
    }

    // ---- India

    private val fssai = FssaiSource(InspectionHttp { null })

    @Test fun fssaiRowsAreACertifiedList() {
        val list = fssai.parse(text("fssai_dominos_dl.html"))
        assertEquals(6, list.size)
        val p = list.first()
        assertTrue(p.first.name.startsWith("JUBILANT FOODWORKS LIMITED (DOMINOS PIZZA)"))
        assertEquals("13319003000133", p.first.key)
        assertEquals("CERTIFIED", p.second.kind)
        assertEquals("Excellent", p.second.grade)
        assertEquals("2026-09-15", p.second.lastDate)
        assertEquals(InspectionStatus.PASS, p.second.status)
    }

    @Test fun fssaiFormAndNearestStates() {
        assertEquals("eateryName=dominos&state=DL&district=&submit=search", fssai.formBody("dominos", "DL"))
        assertEquals("DL", fssai.nearestStates(28.6139, 77.2090).first())
        assertTrue("DL" in fssai.nearestStates(28.46, 77.03))
        assertEquals("MH", fssai.nearestStates(19.07, 72.87).first())
    }

    // ---- Czech Republic

    @Test fun czechTilesCarryLegalNameTradeNameAndAddress() {
        val t = CzechClosuresSource(InspectionHttp { null }).tiles(text("cz_wsearch.html"))
        assertEquals(1, t.size)
        assertEquals("81757", t[0].id)
        assertEquals("I.H.FARM s.r.o.", t[0].legal)
        assertEquals("Statek Oblík", t[0].trade)
        assertEquals("Raná 28, 439 24 Raná", t[0].address)
    }

    @Test fun czechClosureEndToEnd() = runBlocking {
        val log = ArrayList<String>()
        val s = CzechClosuresSource(InspectionHttp { url -> log.add(url); if ("WSearch" in url) text("cz_wsearch.html") else text("cz_wdetail.html") })
        val r = s.lookup("Statek Oblík", "Raná 28, 439 24 Raná, Česko", 50.35, 13.5)!!
        assertEquals(2, log.size)
        assertEquals("https://www.potravinynapranyri.cz/WSearch.aspx?lang=cs&design=default&archive=actual&listtype=tiles&submitsearch=1&stext=Ran%C3%A1%2028", log[0])
        assertEquals("https://www.potravinynapranyri.cz/WDetail.aspx?id=81757&lang=cs&design=default&archive=actual&listtype=tiles", log[1])
        assertEquals("CLOSED_BY_ORDER", r.kind)
        assertEquals(InspectionStatus.FAIL, r.status)
        assertEquals("2026-11-27", r.lastDate)
        assertEquals("Closed by order on 2026-11-27, reopened 2026-11-30", r.headline)
    }

    @Test fun czechPlaceThatIsNotListedCostsOneRequest() = runBlocking {
        val log = ArrayList<String>()
        val s = CzechClosuresSource(InspectionHttp { url -> log.add(url); text("cz_wsearch.html") })
        assertNull(s.lookup("Cafe Different", "Raná 99, 439 24 Raná", 50.35, 13.5))
        assertEquals(1, log.size)
    }

    // ---- South Korea

    private fun gz(vararg lines: String): ByteArray {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(lines.joinToString("\n").toByteArray(Charsets.UTF_8)) }
        return out.toByteArray()
    }

    private val mini = gz(
        "에이치541\t경기도 성남시 분당구 판교역로146번길 20\t1\t2025-06-08",
        "드링크포인트(이탈리)\t경기도 성남시 분당구 판교역로146번길 20\t1\t2025-06-19",
        "에이치123(h123)\t인천광역시 연수구 송도국제대로 123\t2\t2025-06-26",
    )

    private fun kr() = KoreaHygieneSource { mini.inputStream() }

    @Test fun roadKeysReadWithAndWithoutSpaces() {
        assertEquals("판교역로146번길 20", KoreaHygieneSource.roadKey("경기도 성남시 분당구 판교역로146번길 20"))
        assertEquals("판교역로146번길 20", KoreaHygieneSource.roadKey("대한민국 경기도 성남시 분당구 판교역로 146번길 20 현대백화점 9층"))
        assertEquals("송도국제대로 123", KoreaHygieneSource.roadKey("인천광역시 연수구 송도국제대로 123"))
        assertNull(KoreaHygieneSource.roadKey("Seoul"))
    }

    @Test fun koreanNamesMatchByPairsOrALatinWord() {
        assertTrue(KoreaHygieneSource.nameScore("에이치541", "에이치541") == 1.0)
        assertTrue(KoreaHygieneSource.nameScore("드링크포인트 이탈리", "드링크포인트(이탈리)") >= 0.9)
        assertTrue(KoreaHygieneSource.nameScore("h123", "에이치123(h123)") == 1.0)
        assertTrue(KoreaHygieneSource.nameScore("카페 하루", "에이치541") < 0.34)
    }

    @Test fun koreaMatchesAddressThenNativeName() = runBlocking {
        val s = kr()
        val r = s.lookup("드링크포인트 이탈리", "대한민국 경기도 성남시 분당구 판교역로146번길 20", 37.39, 127.11)!!
        assertEquals("CERTIFIED", r.kind)
        assertEquals(InspectionStatus.PASS, r.status)
        assertEquals("Hygiene grade: Excellent", r.headline) // English only on screen: the grade's Hangul is not shown
        assertEquals("2025-06-19", r.lastDate)
        val g = s.lookup("에이치123", "인천광역시 연수구 송도국제대로 123", 37.38, 126.66)!!
        assertEquals("Hygiene grade: Good", g.headline)
        // same building, other tenant: no match
        assertNull(s.lookup("카페 하루", "경기도 성남시 분당구 판교역로146번길 20", 37.39, 127.11))
        // an address without a Korean road: no match
        assertNull(s.lookup("에이치541", "Pangyoyeok-ro 146beon-gil 20, Seongnam", 37.39, 127.11))
    }

    @Test fun theBundledKoreanListLoads() = runBlocking {
        val s = KoreaHygieneSource()
        assertTrue(s.size() > 38_000)
        assertNotNull(s.lookup("에이치541", "경기도 성남시 분당구 판교역로146번길 20", 37.39, 127.11))
    }

    // ---- Florida bundled index

    @Test fun floridaIndexLoadsAndMatchesByZip() = runBlocking {
        val def = InspectionBulkFeeds.all.first { it.id == "us-fl-dbpr" }
        val s = BulkInspectionSource(def)
        assertTrue(s.size() > 40_000)
        assertTrue(s.covers(25.76, -80.19, "US"))
        val r = s.lookup("Salty Flame", "1414 Brickell Avenue, Miami, FL 33131", 25.76, -80.19)!!
        assertEquals(InspectionStatus.PASS, r.status)
        assertEquals("Met inspection standards", r.headline)
        assertTrue(r.authority.startsWith("Florida Department of Business"))
        // no postcode: the unique same-name premises at that house number and street is taken (sp-inspect5; was null)
        assertNotNull(s.lookup("Salty Flame", "1414 Brickell Avenue, Miami, FL", 25.76, -80.19))
        assertNull(s.lookup("Salty Flame", "1415 Brickell Avenue, Miami, FL", 25.76, -80.19))
    }

    // ---- Iceland, Reykjavik

    private val her = ReykjavikHerSource(InspectionHttp { null })

    @Test fun reykjavikCardsCarryRatingAndDate() {
        val c = her.cards(text("her_brikk.html"))
        assertEquals(2, c.size)
        assertEquals("Brikk", c[0].name)
        assertEquals("Mýrargötu 31, 101 Reykjavík", c[0].address)
        assertEquals(2, c[0].rating)
        assertEquals("2024-01-23", c[0].date)
        assertEquals(4, c[1].rating)
        assertEquals("2024-08-19", c[1].date)
        assertEquals("2024-08-19", her.icelandicDay("19. ágúst 2024"))
        assertEquals("2026-12-03", her.icelandicDay("3. desember 2026"))
    }

    @Test fun reykjavikStreetFormsMeetOnNumberAndStem() {
        assertEquals(her.key("Mýrargötu 31, 101 Reykjavík"), her.key("Mýrargata 31, 101 Reykjavík, Iceland"))
        assertEquals(her.key("Háteigsvegi 1, 105 Reykjavík"), her.key("1 Háteigsvegur"))
    }

    @Test fun reykjavikEndToEndTakesTheCardAtTheAddress() = runBlocking {
        val log = ArrayList<String>()
        val s = ReykjavikHerSource(InspectionHttp { url -> log.add(url); text("her_brikk.html") })
        val r = s.lookup("Brikk", "Háteigsvegur 1, 105 Reykjavík", 64.14, -21.91)!!
        assertEquals("https://her.reykjavik.is/?q=brikk", log[0])
        assertEquals(InspectionStatus.PASS, r.status)
        assertEquals("Rating 4 of 5: A few issues", r.headline)
        assertEquals("2024-08-19", r.lastDate)
        val old = s.lookup("Brikk", "Mýrargata 31, 101 Reykjavík", 64.15, -21.95)!!
        assertEquals(InspectionStatus.FAIL, old.status)
    }

    @Test fun reykjavikTakesNoHotelCardForTheRestaurantInsideIt() = runBlocking {
        val page = text("her_brikk.html").replace("Brikk ", "Apotek Hotel - Austurstræti 16 ").replace("Mýrargötu 31,", "Austurstræti 16,")
        val s = ReykjavikHerSource(InspectionHttp { page })
        assertNull(s.lookup("Apotek Restaurant", "Austurstræti 16, 101 Reykjavík", 64.147, -21.94))
        assertNotNull(s.lookup("Apotek Hotel", "Austurstræti 16, 101 Reykjavík", 64.147, -21.94))
    }

    @Test fun reykjavikCardUnderAnotherPostcodeIsAnotherPremises() {
        assertTrue(her.postcodeAgrees("Grandagarður 16, 101 Reykjavík", "Grandagarði 16, 101 Reykjavík"))
        assertFalse(her.postcodeAgrees("Grandagarður 16, 101 Reykjavík", "Grandagarði 16, 801 Selfoss"))
        assertTrue(her.postcodeAgrees("Grandagarður 16", "Grandagarði 16, 801 Selfoss"))
    }

    @Test fun reykjavikTakesNoSameNamedCardAtAnotherAddress() = runBlocking {
        val s = ReykjavikHerSource(InspectionHttp { text("her_brikk.html") })
        // a chain's other premises is another premises: the one card named Brikk is not taken for a place at a street it does not list
        assertNull(s.lookup("Brikk", "Laugavegur 77, 101 Reykjavík", 64.14, -21.92))
    }
}
