package app.vela.ui.place

import app.vela.core.guide.GaultMillauAward
import app.vela.core.guide.MichelinEntry
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GuideAwardMichelinTest {
    private val star = MichelinEntry(38.5449, -121.7405, stars = 2, year = 2019, since = true, ref = "Q1", names = listOf("Alder Table"))

    @Test fun theMichelinLineLeadsWithItsSourceAndMonth() {
        val plan = GuideAwardCard.plan(null, null, michelin = star, asOf = "2026-12")!!
        val line = plan.lines.single()
        assertEquals(GuideAwardCard.Honor.Stars(2), line.honor)
        assertEquals(2019, line.year)
        assertEquals(GuideAwardCard.Origin(openStreetMap = false, asOf = "2026-12", since = true), line.origin)
        assertEquals("https://www.wikidata.org/wiki/Q1", line.url)
        assertNull(plan.footerYear)
    }

    @Test fun itsYearStaysOnItsLineAndOutOfTheGuidesFooter() {
        val plan = GuideAwardCard.plan(GaultMillauAward(15.0, 3, 2026), null, michelin = star, asOf = "2026-12")!!
        assertEquals(2019, plan.lines[0].year)
        assertNull(plan.lines[1].year)
        assertEquals(2026, plan.footerYear)
        assertEquals(false, plan.footerPlural)
    }

    @Test fun noLinkWithExternalLinksHidden() {
        val bib = star.copy(stars = 0, bib = true, ref = "node/5", year = null, since = false)
        val line = GuideAwardCard.plan(null, null, linksOn = false, michelin = bib, asOf = "2026-12")!!.lines.single()
        assertEquals(GuideAwardCard.Honor.BibGourmand, line.honor)
        assertNull(line.url)
        assertEquals(true, line.origin?.openStreetMap)
    }

    @Test fun theMonthIsWrittenOut() {
        assertEquals("December 2026", GuideAwardCard.monthText("2026-12", Locale.ENGLISH))
        assertEquals("", GuideAwardCard.monthText("", Locale.ENGLISH))
    }
}
