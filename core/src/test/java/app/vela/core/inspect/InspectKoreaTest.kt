package app.vela.core.inspect

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * South Korea's hygiene grade across scripts (sp-foodkorea-1202). The fixtures are real places as the map's own search returned them (English name
 * or Hangul, native name, English or Hangul address) in Seoul and Busan, run against the bundled list of 2026-01-30.
 */
class InspectKoreaTest {
    private class Place(val kind: String, val name: String, val native: String?, val addr: String, val listed: String?)

    private val places: List<Place> by lazy {
        val text = InspectKoreaTest::class.java.getResourceAsStream("/app/vela/core/inspect/kr_places.json")!!.bufferedReader(Charsets.UTF_8).readText()
        Json.parseToJsonElement(text).jsonArray.map { e ->
            val o: JsonObject = e.jsonObject
            fun s(k: String) = o[k]?.takeIf { it !is JsonNull }?.jsonPrimitive?.contentOrNull
            Place(s("kind")!!, s("name")!!, s("native"), s("addr")!!, s("listed"))
        }
    }

    private val src = KoreaHygieneSource()

    /** What the catalog does: the map's name first, then the native name. */
    private fun ask(p: Place): InspectionRecord? = runBlocking {
        src.lookup(p.name, p.addr, 37.5, 127.0) ?: p.native?.let { src.lookup(it, p.addr, 37.5, 127.0) }
    }

    @Test fun listedRestaurantsGetTheirGrade() {
        val on = places.filter { it.kind == "on" }
        assertTrue(on.size >= 8)
        for (p in on) {
            val r = ask(p)
            assertNotNull("no row for ${p.name}", r)
            assertEquals("CERTIFIED", r!!.kind)
            assertEquals(p.listed, InspectionMatcher.lastMatch?.name)
            assertTrue(r.headline.startsWith("Hygiene grade: "))
        }
    }

    @Test fun restaurantsNotOnTheListShowNothing() {
        val off = places.filter { it.kind == "off" }
        assertTrue(off.size >= 4)
        for (p in off) assertNull("row for ${p.name}", ask(p))
    }

    @Test fun nearMissesDoNotMatch() {
        val near = places.filter { it.kind == "near" }
        assertEquals(2, near.size)
        for (p in near) assertNull("row for ${p.name}", ask(p))
    }

    @Test fun anotherUnitAtTheSameAddressIsAnotherBusiness() = runBlocking {
        // 국밥생각 is listed at Teheran-ro 4-gil 13; a different restaurant there, or the same name one number away, gets nothing
        val addr = "South Korea, Seoul, Gangnam District, Teheran-ro 4-gil, 13 101호"
        assertNotNull(src.lookup("국밥생각 강남역점", addr, 37.5, 127.0))
        assertNull(src.lookup("국밥사랑 강남역점", addr, 37.5, 127.0))
        assertNull(src.lookup("국밥생각 강남역점", "South Korea, Seoul, Gangnam District, Teheran-ro 4-gil, 14 101호", 37.5, 127.0))
        assertNull(src.lookup("국밥생각 강남역점", "South Korea, Seoul, Seocho District, Teheran-ro 4-gil, 13 101호", 37.5, 127.0))
        // a name with no address, or an address with no Korean road, never matches
        assertNull(src.lookup("국밥생각", null, 37.5, 127.0))
        assertNull(src.lookup("국밥생각", "149 Seorin-dong, Jongno District, Seoul, South Korea", 37.5, 127.0))
    }

    @Test fun hangulAddressesMatchToo() = runBlocking {
        assertNotNull(src.lookup("남포설렁탕", "대한민국 부산광역시 중구 구덕로34번길 5", 35.1, 129.0))
        assertNull(src.lookup("남포설렁탕", "대한민국 부산광역시 동구 구덕로34번길 5", 35.1, 129.0))
    }

    @Test fun romanizationMeetsTheMapsEnglishRoads() {
        assertEquals("namdaemunro", KoreaMatch.roadOf("남대문로 116"))
        assertEquals("pirundaero", KoreaMatch.roadOf("필운대로 3"))
        assertEquals("dongcheonro95beongil", KoreaMatch.roadOf("동천로95번길 14"))
        assertEquals("jungdong1ro", KoreaMatch.roadOf("중동1로 44"))
        assertTrue(KoreaMatch.sameRoad("teheranro4gil", "Teheran-ro 4-gil"))
        assertFalse(KoreaMatch.sameRoad("seochodaero77gil", "Seochodaero74gil"))
        assertTrue(KoreaMatch.sameDistrict(KoreaMatch.romanize("종로"), "Jongno"))
        assertFalse(KoreaMatch.sameDistrict(KoreaMatch.romanize("중"), "Jungnang"))
    }

    @Test fun englishAddressesAreReadInTheirCommonShapes() {
        val a = KoreaMatch.parseEnglish("116 Namdaemun-ro, Jung District, Seoul, South Korea")!!
        assertEquals("116", a.number); assertEquals("Namdaemunro", a.road); assertEquals("Jung", a.district); assertEquals("seoul", a.city)
        val b = KoreaMatch.parseEnglish("South Korea, Seoul, Jung District, Sejong-daero 21-gil, 65 1층")!!
        assertEquals("65", b.number); assertEquals("Sejongdaero21gil", b.road)
        val c = KoreaMatch.parseEnglish("9 B1 Gangnam-daero 96-gil, Gangnam District, Seoul, South Korea")!!
        assertEquals("9", c.number); assertEquals("Gangnamdaero96gil", c.road)
        val d = KoreaMatch.parseEnglish("South Korea, Busan, Haeundae-gu, Jungdong 1-ro, 44 1층")!!
        assertEquals("44", d.number); assertEquals("Jungdong1ro", d.road); assertEquals("Haeundae", d.district)
        assertNull(KoreaMatch.parseEnglish("824-25 Yeoksam-dong, Gangnam District, Seoul, South Korea"))
    }

    @Test fun namesCompareByBrandNotByLooseSyllables() {
        assertTrue(KoreaMatch.sameName("드링크포인트 이탈리", "드링크포인트(이탈리)"))
        assertTrue(KoreaMatch.sameName("주식회사 맛나 한식당", "맛나한식당"))
        assertFalse(KoreaMatch.sameName("스시 누하", "스시 노하"))
        assertFalse(KoreaMatch.sameName("동동국밥 부산시청점", "프랭크버거(부산시청점)"))
        assertTrue(KoreaMatch.sameBrand("훈타 을지로점", "훈타"))
        assertFalse(KoreaMatch.sameBrand("삼형제김밥", "삼형제국밥"))
        assertFalse(KoreaMatch.sameBrand("삼형제김밥", "삼형제김밥천국"))
    }

    @Test fun spellingVariantsNeedOneJamoNotAnotherSyllable() {
        assertTrue(KoreaMatch.oneJamoApart("갓덴스시", "갓텐스시"))
        assertTrue(KoreaMatch.sameNameSpelled("갓덴스시 롯데월드몰점", "갓텐스시 롯데월드몰"))
        // pairs read off the list, one syllable apart at one address and each another business
        assertFalse(KoreaMatch.sameNameSpelled("하루빈 롯데백화점광복점", "하루쿡 롯데백화점광복점"))
        assertFalse(KoreaMatch.sameNameSpelled("이마트김밥", "이마트초밥"))
        assertFalse(KoreaMatch.sameNameSpelled("대보유통(주)화성(하)휴게소(한식당)", "대보유통(주)화성(하)휴게소(양식당)"))
        assertFalse(KoreaMatch.sameNameSpelled("정읍녹두장군(하행)휴게소양식코너", "정읍녹두장군(하행)휴게소분식코너"))
        // a one-jamo slip outside one sound family, and a changed number, are other names
        assertFalse(KoreaMatch.sameNameSpelled("양식당", "한식당"))
        assertFalse(KoreaMatch.sameNameSpelled("사파리스낵 4점", "사파리스넥 3점"))
    }

    @Test fun loanwordRoadsMeetTheirEnglishSpelling() {
        assertEquals("olympicro", KoreaMatch.roadWordOf("올림픽로 300"))
        assertEquals("olympicro35gil", KoreaMatch.roadWordOf("올림픽로35길 7"))
        assertNull(KoreaMatch.roadWordOf("테헤란로4길 13"))
        assertTrue(KoreaMatch.sameRoad("olympicro", KoreaMatch.parseEnglish("300 Olympic-ro, Songpa District, Seoul")!!.road))
    }

    @Test fun theRowIsEnglishOnly() {
        val r = ask(places.first { it.kind == "on" })!!
        val shown = listOf(r.headline, r.statusText, r.authority, r.grade.orEmpty()) + r.history.map { it.result }
        for (s in shown) assertFalse("Hangul in: $s", s.any { it in '가'..'힣' })
        assertTrue(r.headline.matches(Regex("Hygiene grade: (Excellent|Good|Fair)")))
    }

    @Test fun theSourceIsOnlyInsideSouthKorea() {
        assertTrue(src.covers(37.566, 126.978, null))
        assertTrue(src.covers(35.18, 129.07, null))
        assertTrue(src.covers(33.5, 126.53, null))
        assertFalse(src.covers(33.59, 130.40, null)) // Fukuoka
        assertFalse(src.covers(34.20, 129.30, null)) // Tsushima
        assertFalse(InspectionOff.reasons.containsKey("kr-mfds-hygiene"))
    }
}
