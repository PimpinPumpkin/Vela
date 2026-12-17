package app.vela.core.inspect

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/**
 * Hong Kong's license suspension list (sp-foodasia-1202). The page is the FEHD's own, saved 2026-12-02; the places are real restaurants as the map's search
 * returned them (English or Chinese name, English address with the Chinese house number counter).
 */
class InspectHongKongTest {
    private val gets = ArrayList<String>()
    private fun source(day: String = "2026-12-02") = FehdSuspensionSource(
        { url -> gets.add(url); InspectHongKongTest::class.java.getResourceAsStream("/app/vela/core/inspect/hk_suspended.html")!!.bufferedReader(Charsets.UTF_8).readText() },
        { LocalDate.parse(day) },
    )
    private val src = source()
    private val natives = mapOf("Kam Ming Chiu Chow Restaurant" to "金銘潮州粉麵餐廳")
    /** What the catalog does: the map's name first, then the native name. */
    private fun ask(name: String, addr: String) = runBlocking { src.lookup(name, addr, 22.3, 114.17) ?: natives[name]?.let { src.lookup(it, addr, 22.3, 114.17) } }

    @Test fun listedRestaurantsGetTheirSuspension() {
        val cases = listOf(
            "Kam Ming Chiu Chow Restaurant" to "Jolly Garden, 151 Reclamation St, Yau Ma Tei, Kowloon, Hong Kong",
            "Hong Lin Restaurant" to "地下, 143-145號 Tung Choi St, Mong Kok, Kowloon, Hong Kong",
            "君戶鍋貼大王 (新蒲崗)" to "44-46號 Yan Oi St, San Po Kong, Kowloon, Hong Kong",
            "甄記冰室" to "Hong Kong, New Territories, Siu Lek Yuen, On Ping St, 6號, New Trade Plaza, 地下11號舖",
            "My Cafe" to "2號 Chui Tin St, Tai Wai, New Territories, Hong Kong",
            "Biu Kee Lok Yuen" to "149 Fuk Wa St, Sham Shui Po, Kowloon, Hong Kong",
        )
        for ((n, a) in cases) {
            val r = ask(n, a)
            assertNotNull("no row for $n", r)
            assertEquals("CLOSED_BY_ORDER", r!!.kind)
            assertTrue(r.headline.startsWith("License suspended on 2026-"))
            assertEquals(InspectionStatus.FAIL, r.status) // all of these have reopened
        }
    }

    @Test fun anotherBusinessOrAnotherAddressGetsNothing() {
        val addr = "Jolly Garden, 151 Reclamation St, Yau Ma Tei, Kowloon, Hong Kong"
        assertNotNull(ask("Kam Ming Chiu Chow Restaurant", addr))
        // the same building, another business; the same name, another street number and another street
        assertNull(ask("Jolly Garden Dim Sum", addr))
        assertNull(ask("Kam Ming Chiu Chow Restaurant", addr.replace("151", "153")))
        assertNull(ask("Kam Ming Chiu Chow Restaurant", "15號 Chuk Yuen Rd, Chuk Un, Kowloon, Hong Kong"))
        // another branch of a listed brand elsewhere; a name with no street address
        assertNull(ask("Yat Cafe", "53號 Cheung Ning St, To Kwa Wan, Kowloon, Hong Kong"))
        assertNull(ask("Kam Ming Chiu Chow Restaurant", "Yau Ma Tei, Kowloon, Hong Kong"))
    }

    @Test fun theStatusFollowsTheDates() {
        val rows = source().parse(InspectHongKongTest::class.java.getResourceAsStream("/app/vela/core/inspect/hk_suspended.html")!!.bufferedReader(Charsets.UTF_8).readText())
        assertTrue(rows.size >= 50)
        val running = rows.first { it.from == LocalDate.parse("2026-11-28") }
        val s = source()
        assertEquals(InspectionStatus.CLOSED, s.toRecord(running, LocalDate.parse("2026-12-02")).status)
        assertEquals("License suspended on 2026-11-28 until 2026-12-04", s.toRecord(running, LocalDate.parse("2026-12-02")).headline)
        val after = s.toRecord(running, LocalDate.parse("2026-12-05"))
        assertEquals(InspectionStatus.FAIL, after.status)
        assertTrue(after.headline.endsWith(", reopened"))
        // a suspension that has not started shows nothing
        assertNull(runBlocking { source("2026-11-01").lookup("CHEF PAUL GOURMET MP", "SHOP 1902A, 19/F, MANULIFE PLACE, 348 KWUN TONG ROAD, KWUN TONG, KOWLOON", 22.3, 114.2) })
    }

    @Test fun oneRequestAndEnglishOnly() {
        gets.clear()
        val r = ask("Hong Lin Restaurant", "地下, 143-145號 Tung Choi St, Mong Kok, Kowloon, Hong Kong")!!
        assertEquals(listOf(FehdSuspensionSource.URL), gets)
        for (s in listOf(r.headline, r.statusText, r.authority) + r.history.map { it.result }) assertFalse("Chinese in: $s", s.any { it in '\u4e00'..'\u9fff' })
    }

    @Test fun addressesAreReadInTheirCommonShapes() {
        assertEquals("348 KWUN TONG ROAD", FehdSuspensionSource.streetPart("SHOP 1902A, 19/F, MANULIFE PLACE, 348 KWUN TONG ROAD, KWUN TONG, KOWLOON"))
        assertEquals("88 SAN SHING AVENUE", FehdSuspensionSource.streetPart("SHOP 10, G/F, JUBILEE PLAZA, ROYAL JUBILEE, NO. 88 SAN SHING AVENUE, SHEUNG SHUI, NEW TERRITORIES"))
        assertEquals("143-145 Tung Choi St", FehdSuspensionSource.streetPart("地下, 143-145號 Tung Choi St, Mong Kok, Kowloon, Hong Kong"))
        assertEquals("6 On Ping St", FehdSuspensionSource.streetPart("Hong Kong, New Territories, Siu Lek Yuen, On Ping St, 6號, New Trade Plaza"))
        assertNull(FehdSuspensionSource.streetPart("Central, Hong Kong Island, Hong Kong"))
    }

    @Test fun aPlaceWithAStreetAndADistrictButNoHouseNumberMatchesOnTheStreet() {
        // the map's place page often has "Reclamation Street, Yau Ma Tei, Hong Kong" (seen on the emulator for Kam Ming, Hong Lin and My Cafe)
        assertNotNull(ask("Hong Lin Restaurant", "Tung Choi Street, Mong Kok, Hong Kong"))
        assertNotNull(ask("Biu Kee Lok Yuen", "Fuk Wa Street, Sham Shui Po, Hong Kong"))
        // the district word must agree with the list: the list says Sha Tin for My Cafe and the map says Tai Wai, which the
        // Sha Tin District covers (SUB_AREAS, from the district council's own boundary description), so the row shows
        assertNotNull(ask("My Cafe", "Chui Tin Street, Tai Wai, Hong Kong"))
        assertNotNull(ask("Kam Ming Chiu Chow Restaurant", "Reclamation Street, Yau Ma Tei, Hong Kong"))
        // another street, another district, another business, or a street with no district: nothing
        assertNull(ask("Hong Lin Restaurant", "Fife Street, Mong Kok, Hong Kong"))
        assertNull(ask("Hong Lin Restaurant", "Tung Choi Street, Sham Shui Po, Hong Kong"))
        assertNull(ask("Tung Choi Street Dim Sum", "Tung Choi Street, Mong Kok, Hong Kong"))
        assertNull(ask("Hong Lin Restaurant", "Tung Choi Street, Hong Kong"))
        assertNull(ask("Hong Lin Restaurant", "Mong Kok, Hong Kong"))
    }
}
