package app.vela.core.safety

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** sp-crimeworld2-1201: an area table with only general theft feeds the theft slot as "Theft", never as "Pickpocketing". */
class GeneralTheftAreaTest {
    private fun area(general: Boolean, n: Int) = AreaData(
        "t", "Testville", AreaUnit.MUNICIPALITY, mapOf(SafetyCategory.THEFT_PERSON to n), 10_000,
        mapOf(SafetyCategory.THEFT_PERSON to 10.0), "the national rate", "2025", generalTheft = general,
    )

    @Test fun `general theft notice and page row say Theft`() {
        val a = SafetyScorer.scoreArea(area(true, 1_000), LatLng(0.0, 0.0), "x", 1L)
        assertTrue(a.generalTheft)
        val text = a.notices.single().headline + a.notices.single().text
        assertTrue(text, "Theft is" in a.notices.single().headline)
        assertFalse(text.contains("Pickpocketing", ignoreCase = true) || text.contains("pickpocketing"))
        val row = SafetyPageModels.assessFigures(a).single()
        assertEquals("Theft", row.name)
        assertEquals("theft", row.noun)
    }

    @Test fun `a table with person theft keeps the pickpocketing words`() {
        val a = SafetyScorer.scoreArea(area(false, 1_000), LatLng(0.0, 0.0), "x", 1L)
        assertFalse(a.generalTheft)
        assertEquals("Pickpocketing is higher than usual in Testville".substring(0, 11), a.notices.single().headline.substring(0, 11))
        assertEquals("Pickpocketing", SafetyPageModels.assessFigures(a).single().name)
    }

    @Test fun `the flag survives the stored copy`() {
        val a = SafetyScorer.scoreArea(area(true, 1_000), LatLng(0.0, 0.0), "x", 1L)
        assertTrue(SafetyCodec.decode(SafetyCodec.encode(a))!!.generalTheft)
    }
}
