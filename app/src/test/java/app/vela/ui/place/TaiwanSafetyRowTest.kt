package app.vela.ui.place

import app.vela.core.model.LatLng
import app.vela.core.safety.CrimeLabel
import app.vela.core.safety.SafetyFetcher
import app.vela.core.safety.SafetyHttp
import app.vela.core.safety.SafetyPlaceCountry
import app.vela.core.safety.SafetyReply
import app.vela.core.safety.SafetyRepository
import app.vela.core.safety.SafetySources
import app.vela.core.safety.SafetyWorld
import app.vela.core.safety.SafetyWorldSource
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The place sheet's safety row at a Taipei restaurant, through the whole path: the land survey point query (its JSON reply as read on
 * 2026-12-04 for the Din Tai Fung at Taipei 101), the township table, the repository and the row's view. Xinyi's counts are all under the
 * notice minimum, so the area classifies Low (Taiwan's homicide row anchors it) but no row carries a level of its own; the sheet row shows
 * the counts under the neutral "Crime reports" title, the same as any other quiet Low area, instead of disappearing.
 */
class TaiwanSafetyRowTest {
    private val nlsc = "{\"ctyCode\":\"A\",\"ctyName\":\"臺北市\",\"officeCode\":\"AD\",\"officeName\":\"松山\",\"sectCode\":\"0688\"," +
        "\"sectName\":\"信義段四小段\",\"townCode\":\"A17\",\"townName\":\"信義區\",\"villageCode\":\"63000020001\",\"villageName\":\"西村里\"}"
    private val dtf = LatLng(25.0333371, 121.5646596)
    private val address = "110, Taiwan, Taipei City, Xinyi District, Xicun Village, City Hall Rd, 45號B1"

    /** Answers the land survey query only; every other host fails at the socket. */
    private inner class Http : SafetyHttp {
        override suspend fun get(url: String, headers: Map<String, String>, body: String?): SafetyReply? =
            if ("api.nlsc.gov.tw" in url) SafetyReply(200, nlsc) else null
    }

    private fun assess() = runBlocking {
        SafetyRepository(SafetySources.default(SafetyFetcher(Http())), world = SafetyWorldSource()).assess(dtf, SafetyPlaceCountry.isoOf(address))
    }

    @Test fun theTownshipTableAnswersWithCountsAndALowClassification() {
        val a = assess()
        assertNotNull("the township table answers for Xinyi", a)
        assertEquals("tw-township", a!!.sourceId)
        assertEquals("Xinyi District, Taipei City", a.areaName)
        assertNotNull("Taiwan has a homicide row, so the classifier labels the area", a.classification)
        assertEquals(CrimeLabel.LOW, a.classification!!.label)
        assertTrue("every count is under the notice minimum", a.notices.isEmpty())
        assertTrue(a.counts.isNotEmpty())
    }

    @Test fun aCountryTierTaiwanPageCreditsTheNationalPoliceAgency() {
        assertTrue(SafetyWorld.sourceNameFor("TW").startsWith("National Police Agency"))
        assertEquals("UNODC homicide statistics", SafetyWorld.sourceNameFor("AE"))
    }

    @Test fun theRowShowsTheFiguresUnderTheNeutralTitle() {
        val v = SafetyUiLogic.view(assess())
        assertNotNull(v)
        assertNotNull("a row is drawn", v!!.level)
        assertFalse("no level is claimed", v.leveled)
        assertEquals("Xinyi District, Taipei City", v.area)
        assertTrue(v.figures.isNotEmpty())
        assertTrue(SafetyUiLogic.secondLine(v).startsWith("Xinyi District, Taipei City"))
    }
}
