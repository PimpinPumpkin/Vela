package app.vela.core.safety

import app.vela.core.model.LatLng
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** sp-safetywords-1202: the page's heading and caption name the level a table's own tier label names ("district level" reads "District: ..."), never "City". */
class SafetyLevelWordsTest {
    private class Http : SafetyHttp {
        override suspend fun get(url: String, headers: Map<String, String>, body: String?): SafetyReply? = null
    }

    private fun model(p: LatLng, iso: String? = null): SafetyPageModel {
        val a = runBlocking { SafetyRepository(SafetySources.default(SafetyFetcher(Http())), world = SafetyWorldSource()).assess(p, iso) } ?: error("no answer at $p")
        return SafetyPageModels.of(a) ?: error("no model at $p")
    }

    private fun check(p: LatLng, word: String, iso: String? = null) {
        val m = model(p, iso)
        assertTrue("${m.heading} at $p", m.heading!!.startsWith("$word: "))
        assertEquals(word, m.scopeWord)
        assertTrue(m.caption!!, m.caption!!.contains("the whole ${word.lowercase()} of "))
    }

    @Test fun `the noun comes from the words before level, and a label without that suffix has none`() {
        assertEquals("district", SafetyPageModels.levelNounOf("district level"))
        assertEquals("council area", SafetyPageModels.levelNounOf("council area level"))
        assertEquals("territorial authority", SafetyPageModels.levelNounOf("territorial authority level"))
        assertEquals("Garda station area", SafetyPageModels.levelNounOf("Garda station area level"))
        assertNull(SafetyPageModels.levelNounOf("neighborhood level, Nov 2025 to Oct 2026"))
        assertNull(SafetyPageModels.levelNounOf("city level"))
        assertNull(SafetyPageModels.levelNounOf("country level"))
        assertNull(SafetyPageModels.levelNounOf(""))
    }

    @Test fun `Malawi and Uganda read district, Kenya county, Nigeria state, Tanzania region`() {
        check(LatLng(-13.9626, 33.7741), "District")
        check(LatLng(2.7747, 32.2990), "District")        // Gulu
        check(LatLng(-1.2864, 36.8172), "County")
        check(LatLng(6.5244, 3.3792), "State")
        check(LatLng(-6.7924, 39.2083), "Region")
    }

    @Test fun `Zimbabwe keeps its province wording`() = check(LatLng(-17.8292, 31.0522), "Province")

    @Test fun `German districts, Scottish council areas, New Zealand territorial authorities and Finnish municipalities`() {
        check(LatLng(47.9990, 7.8421), "District", "DE")
        check(LatLng(55.8642, -4.2518), "Council area")
        check(LatLng(-36.8485, 174.7633), "District")
        check(LatLng(60.1699, 24.9384), "Municipality", "FI")
    }

    @Test fun `the United States fallback reads city, county and state`() {
        check(LatLng(38.5449, -121.7405), "City")
        check(LatLng(38.70, -121.95), "County")
        check(LatLng(37.779, -117.632), "State")
    }

    @Test fun `Kampala reads the metropolitan police area`() {
        val m = model(LatLng(0.3136, 32.5811))
        assertEquals("Metro area: Kampala", m.heading)
        assertTrue(m.caption!!, m.caption!!.contains("the whole metro area of Kampala"))
    }
}
