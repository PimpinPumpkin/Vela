package app.vela.core.inspect

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Taipei's restaurant hygiene grade list (sp-foodasia-1202). The fixtures are real places as the map's own search returned them (English or Chinese name,
 * native name, English address with Chinese house numbers), run against the bundled list of 2026-12-02.
 */
class InspectTaiwanTest {
    private val src = TaiwanHygieneSource()
    private val ask = { name: String, native: String?, addr: String ->
        runBlocking { src.lookup(name, addr, 25.04, 121.55) ?: native?.let { src.lookup(it, addr, 25.04, 121.55) } }
    }

    private fun nfc(s: String?) = s?.let { java.text.Normalizer.normalize(it, java.text.Normalizer.Form.NFC) }

    private class P(val name: String, val native: String?, val addr: String, val listed: String)

    private val on = listOf(
        P("Wulao Xinyi", "無老鍋(台北信義店)", "110, Taiwan, Taipei City, Xinyi District, 信義區 Songshou Rd, 22號2 樓", "無老鍋-台北信義店"),
        P("The Ukai Taipei", null, "110, Taiwan, Taipei City, Xinyi District, Xicun Village, Songzhi Rd, 17號46樓", "the ukai taipei"),
        P("Taïrroir", "Taïrroir 態芮", "104053, Taiwan, Taipei City, Zhongshan District, Jintai Village, Lequn 3rd Rd, 299號6樓", "Taïrroir 態芮"),
        P("La Vie by Thomas Bühner 餐廳", null, "No. 200號, Lequn 3rd Rd, Jintai Village, Zhongshan District, Taipei City, Taiwan 10491", "La Vie by Thomas Bühner"),
        P("Tempura Sugimura", "天婦羅 杉村", "104, Taiwan, Taipei City, Zhongshan District, Jintai Village, Lequn 2nd Rd, 199號中城廣場2樓", "天婦羅 杉村"),
        P("Dian Shui Lou", "點水樓(大直店)", "104, Taiwan, Taipei City, Zhongshan District, Lequn 3rd Rd, 299號3樓-5樓", "點水樓 - 大直店"),
    )

    @Test fun listedRestaurantsGetTheirGrade() {
        for (p in on) {
            InspectionMatcher.lastMatch = null
            val r = ask(p.name, p.native, p.addr)
            assertNotNull("no row for ${p.name}", r)
            assertEquals("CERTIFIED", r!!.kind)
            assertEquals(nfc(p.listed), nfc(InspectionMatcher.lastMatch?.name))
            assertTrue(r.headline.matches(Regex("Hygiene grade: (Excellent|Good)")))
        }
    }

    @Test fun anotherBusinessInTheSameBuildingGetsNothing() {
        // the Ukai is listed at Songzhi Rd 17; the other restaurants of that building (a tower of them) are not on the list
        assertNull(ask("Saffron 46", null, "110, Taiwan, Taipei City, Xinyi District, Xicun Village, Songzhi Rd, 17號46F"))
        assertNull(ask("HaiDiLao Taipei Breeze NanShan Branch", "海底撈火鍋 信義微風南山店", "110, Taiwan, Taipei City, Xinyi District, Xicun Village, Songzhi Rd, 17號B2 (地下二樓"))
        assertNull(ask("Yakiniku Zonzen Taipei Xinyi Branch", "燒肉中山｜台北信義", "11051, Taiwan, Taipei City, Xinyi District, 信義區 Songshou Rd, 12號ATT4Fun10樓"))
    }

    @Test fun theAddressMustAgreeNotOnlyTheName() {
        val addr = "110, Taiwan, Taipei City, Xinyi District, Xicun Village, Songzhi Rd, 17號46樓"
        assertNotNull(ask("The Ukai Taipei", null, addr))
        // another house number, another road, another district, a name with no address: no row
        assertNull(ask("The Ukai Taipei", null, addr.replace("17號", "19號")))
        assertNull(ask("The Ukai Taipei", null, addr.replace("Songzhi Rd", "Songshou Rd")))
        assertNull(ask("The Ukai Taipei", null, addr.replace("Xinyi District", "Daan District")))
        assertNull(runBlocking { src.lookup("The Ukai Taipei", null, 25.04, 121.55) })
        assertNull(runBlocking { src.lookup("The Ukai Taipei", "Taipei City, Taiwan", 25.04, 121.55) })
    }

    @Test fun chineseAddressesMatchToo() {
        assertNotNull(ask("無老鍋(台北信義店)", null, "台北市信義區松壽路22號2樓"))
        assertNull(ask("無老鍋(台北信義店)", null, "台北市大安區松壽路22號2樓"))
    }

    @Test fun theRowIsEnglishOnly() {
        val r = ask(on[0].name, on[0].native, on[0].addr)!!
        for (s in listOf(r.headline, r.statusText, r.authority, r.grade.orEmpty()) + r.history.map { it.result }) assertFalse("Chinese in: $s", s.any { it in '\u4e00'..'\u9fff' })
    }

    @Test fun addressesAreReadInTheirCommonShapes() {
        val a = TaiwanMatch.parse("104, Taiwan, Taipei City, Zhongshan District, Lequn 3rd Rd, 299號3樓-5樓")!!
        assertEquals("中山區", a.district); assertEquals("299", a.number); assertEquals("lequn3", a.roadKey)
        val b = TaiwanMatch.parse("106, Taiwan, Taipei City, Da’an District, Cheng'an Village, Section 3, Zhongxiao E Rd, 268號4樓")!!
        assertEquals("大安區", b.district); assertEquals("zhongxiaodong", b.roadKey); assertEquals("3", b.section)
        val c = TaiwanMatch.parse("台北市松山區敦化北路340之10號2樓")!!
        assertEquals("340-10", c.number); assertEquals("敦化北路", c.road)
        assertNull(TaiwanMatch.parse("Taipei City, Taiwan"))
    }

    @Test fun namesAreEqualAfterNormalizationNotSimilar() {
        assertTrue(TaiwanMatch.sameName("麥當勞", "麥當勞-台北北安"))
        assertTrue(TaiwanMatch.sameName("台北101", "臺北101"))
        assertFalse(TaiwanMatch.sameName("麥當勞", "肯德基-麥當勞路店"))
        assertFalse(TaiwanMatch.sameName("小吃", "小吃"))
        assertFalse(TaiwanMatch.sameName("鼎泰豐", "鼎泰豐小籠包"))
    }
}
