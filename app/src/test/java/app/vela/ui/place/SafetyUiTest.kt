package app.vela.ui.place

import app.vela.core.model.LatLng
import app.vela.core.safety.BusiestHours
import app.vela.core.safety.CrimeCategoryFigure
import app.vela.core.safety.CrimeClassification
import app.vela.core.safety.CrimeLabel
import app.vela.core.safety.Denominator
import app.vela.core.safety.SeverityClass
import app.vela.core.safety.SafetyAssessment
import app.vela.core.safety.SafetyCategory
import app.vela.core.safety.SafetyLevel
import app.vela.core.safety.SafetyNotice
import app.vela.core.safety.SafetyTier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SafetyUiTest {
    private fun notice(cat: SafetyCategory, level: SafetyLevel, count: Int, ratio: Double = 3.6) =
        SafetyNotice(cat, level, count, 10.0, ratio, 0, null, "within 300 m", cat.headline, "text")

    private fun assessment(notices: List<SafetyNotice>, counts: Map<SafetyCategory, Int>, tier: SafetyTier = SafetyTier.POINT, area: String = "Toronto") = SafetyAssessment(
        center = LatLng(43.65, -79.38), sourceId = "toronto", attribution = "Toronto Police Service",
        periodLabel = "Jan to Dec 2025", unitPhrase = "within 300 m", cityName = "Toronto",
        notices = notices, counts = counts, busiest = null, exposureAdjusted = false,
        truncated = false, computedAtMs = 0L, tier = tier, areaName = area,
    )

    private fun fig(cat: SafetyCategory, count: Int, included: Boolean = true) = SafetyFigure(cat, count, null, null, null, included)

    @Test fun `the gate needs the setting on and no offline`() {
        assertTrue(SafetyNotes.allowed(on = true, offline = false, lowData = false))
        assertFalse(SafetyNotes.allowed(on = false, offline = false, lowData = false))
        assertFalse(SafetyNotes.allowed(on = true, offline = true, lowData = false))
        assertFalse(SafetyNotes.allowed(on = true, offline = false, lowData = true))
    }

    @Test fun `no data draws nothing and the fallback labels follow the thresholds`() {
        assertNull(SafetyUiLogic.shownLevel(null))
        assertNull(SafetyUiLogic.shownLevel(assessment(emptyList(), mapOf(SafetyCategory.VIOLENCE to 4))))
        assertEquals(ShownLevel.LOW, SafetyUiLogic.fallbackLevel(0.6))
        assertEquals(ShownLevel.MODERATE, SafetyUiLogic.fallbackLevel(0.61))
        assertEquals(ShownLevel.MODERATE, SafetyUiLogic.fallbackLevel(2.49))
        assertEquals(ShownLevel.HIGH, SafetyUiLogic.fallbackLevel(2.5))
        val a = assessment(listOf(notice(SafetyCategory.VIOLENCE, SafetyLevel.HIGH, 40, ratio = 3.0)), mapOf(SafetyCategory.VIOLENCE to 40))
        assertEquals(ShownLevel.HIGH, SafetyUiLogic.shownLevel(a))
    }

    @Test fun `two kinds read mostly A and B`() {
        val f = listOf(fig(SafetyCategory.VIOLENCE, 300), fig(SafetyCategory.ROBBERY, 250), fig(SafetyCategory.VEHICLE, 40))
        assertEquals("mostly violent crime and robberies", SafetyUiLogic.kindsText(f, ShownLevel.HIGH))
    }

    @Test fun `one dominant kind reads mostly A`() {
        val f = listOf(fig(SafetyCategory.VEHICLE, 700), fig(SafetyCategory.VIOLENCE, 100), fig(SafetyCategory.ROBBERY, 50))
        assertEquals("mostly car crime", SafetyUiLogic.kindsText(f, ShownLevel.MODERATE))
        assertEquals("mostly pickpocketing", SafetyUiLogic.kindsText(listOf(fig(SafetyCategory.THEFT_PERSON, 20)), ShownLevel.HIGH))
    }

    @Test fun `a kind not counted in the level is never named`() {
        val f = listOf(fig(SafetyCategory.WEAPONS, 900, included = false), fig(SafetyCategory.VIOLENCE, 100), fig(SafetyCategory.ROBBERY, 80))
        assertEquals("mostly violent crime and robberies", SafetyUiLogic.kindsText(f, ShownLevel.HIGH))
    }

    @Test fun `a low area names nothing or the one kind that stands out`() {
        assertEquals("few reports of any kind", SafetyUiLogic.kindsText(emptyList(), ShownLevel.LOW))
        assertEquals("few reports of any kind", SafetyUiLogic.kindsText(listOf(fig(SafetyCategory.VIOLENCE, 6), fig(SafetyCategory.VEHICLE, 5)), ShownLevel.LOW))
        assertEquals("some car crime", SafetyUiLogic.kindsText(listOf(fig(SafetyCategory.VEHICLE, 40), fig(SafetyCategory.VIOLENCE, 8)), ShownLevel.LOW))
        assertEquals("few reports of any kind", SafetyUiLogic.kindsText(listOf(fig(SafetyCategory.VEHICLE, 6), fig(SafetyCategory.VIOLENCE, 1)), ShownLevel.LOW))
    }

    @Test fun `the second line is area dot kinds and falls back to the area alone`() {
        val f = listOf(fig(SafetyCategory.VIOLENCE, 300), fig(SafetyCategory.ROBBERY, 250))
        assertEquals("Moss Park · mostly violent crime and robberies", SafetyUiLogic.secondLine(SafetyView(ShownLevel.HIGH, "Moss Park", f, "")))
        assertEquals("Leaside · few reports of any kind", SafetyUiLogic.secondLine(SafetyView(ShownLevel.LOW, "Leaside", emptyList(), "")))
        assertEquals("Moss Park", SafetyUiLogic.secondLine(SafetyView(ShownLevel.HIGH, "Moss Park", emptyList(), "")))
    }

    @Test fun `the adapter names the city for a point answer and the counts line reads singular plural thousands`() {
        val a = assessment(listOf(notice(SafetyCategory.VIOLENCE, SafetyLevel.HIGH, 214, ratio = 3.6)), mapOf(SafetyCategory.VIOLENCE to 214, SafetyCategory.ROBBERY to 1))
        val v = SafetyUiLogic.view(a)!!
        assertEquals("Toronto", v.area)
        assertEquals("in the past 12 months", v.periodPhrase)
        assertEquals(SafetyCategory.VIOLENCE, v.figures.first().category)
        assertEquals("214 reports in the past 12 months", SafetyUiLogic.countsLine(v.figures[0], v.periodPhrase))
        assertEquals("1 report in the past 12 months", SafetyUiLogic.countsLine(v.figures[1], v.periodPhrase))
        assertEquals("1,234 reports", SafetyUiLogic.countsLine(fig(SafetyCategory.VEHICLE, 1234), ""))
        assertEquals("1,234,567", SafetyUiLogic.grouped(1234567))
    }

    @Test fun `parking note only when vehicle crime is elevated`() {
        assertFalse(SafetyUiLogic.parkingElevated(null))
        assertFalse(SafetyUiLogic.parkingElevated(assessment(listOf(notice(SafetyCategory.VIOLENCE, SafetyLevel.HIGH, 90)), mapOf(SafetyCategory.VIOLENCE to 90))))
        assertTrue(SafetyUiLogic.parkingElevated(assessment(listOf(notice(SafetyCategory.VEHICLE, SafetyLevel.HIGHER, 60)), mapOf(SafetyCategory.VEHICLE to 60))))
        assertEquals("6 pm to 9 pm (34% of reports with a time)", SafetyUiLogic.busiestLine(BusiestHours(18, 0.34)))
    }

    private fun cat(key: String, plural: String, n: Int, share: Double, included: Boolean = true) =
        CrimeCategoryFigure(key, key, plural, SeverityClass.VIOLENT, n, null, CrimeLabel.HIGH, included, share, 2.0)

    private fun classified(label: CrimeLabel, area: String, main: List<CrimeCategoryFigure>, tier: SafetyTier = SafetyTier.NEIGHBOURHOOD) = assessment(
        emptyList(), emptyMap(), tier, "Toronto",
    ).withClassification(CrimeClassification(area, "Toronto", tier, "Nov 2025 to Oct 2026", label, atLevel(label, main), atLevel(label, main), "", null, Denominator.RESIDENTS, 1.0, null, 1.0))

    /** The figures at the level the test names: the headline is the highest counted row level, so a test that names Moderate builds Moderate rows. */
    private fun atLevel(label: CrimeLabel, figs: List<CrimeCategoryFigure>) =
        figs.map { CrimeCategoryFigure(it.key, it.name, it.plural, it.severity, it.count, it.ratePer100k, label, it.included, it.contribution, it.index) }

    private val forbidden = listOf("typical", "average", "%", " times", "x ")

    @Test fun `classification drives the label the second line and the planner title`() {
        val main = listOf(cat("violence", "assaults", 300, 0.5), cat("robbery", "robberies", 250, 0.4), cat("vehicle", "vehicle thefts", 40, 0.1))
        val high = SafetyUiLogic.view(classified(CrimeLabel.HIGH, "Moss Park", main))!!
        assertEquals(ShownLevel.HIGH, high.level)
        assertEquals("Moss Park, Toronto · mostly violent crime and robberies", SafetyUiLogic.secondLine(high))
        val mod = SafetyUiLogic.view(classified(CrimeLabel.MODERATE, "Leaside", listOf(cat("break_enter", "break-ins", 90, 0.9))))!!
        assertEquals(ShownLevel.MODERATE, mod.level)
        assertEquals("Leaside, Toronto · mostly break-ins", SafetyUiLogic.secondLine(mod))
        val low = SafetyUiLogic.view(classified(CrimeLabel.LOW, "Edison Park", main))!!
        assertEquals(ShownLevel.LOW, low.level)
        assertEquals("Edison Park, Toronto · few reports of any kind", SafetyUiLogic.secondLine(low))
        for (v in listOf(high, mod, low)) {
            val text = SafetyUiLogic.secondLine(v).lowercase()
            forbidden.forEach { assertFalse("$text has $it", text.contains(it)) }
        }
    }

    @Test fun `at most two kinds and a theft kind reads thefts`() {
        val main = listOf(cat("theft_person", "street thefts", 80, 0.5), cat("vehicle", "vehicle thefts", 70, 0.3), cat("violence", "assaults", 60, 0.2))
        assertEquals("Downtown, Toronto · mostly pickpocketing and car crime", SafetyUiLogic.secondLine(SafetyUiLogic.view(classified(CrimeLabel.HIGH, "Downtown", main))!!))
    }

    @Test fun `no label means no row and a city tier answer still reads one of the three`() {
        assertNull(SafetyUiLogic.view(classified(CrimeLabel.NONE, "Nowhere", emptyList())))
        val city = SafetyUiLogic.view(classified(CrimeLabel.MODERATE, "Toronto", listOf(cat("violence", "assaults", 10, 1.0)), SafetyTier.CITY))!!
        assertEquals(ShownLevel.MODERATE, city.level)
        assertEquals("Toronto · mostly violent crime", SafetyUiLogic.secondLine(city))
    }

    @Test fun `the page reads the classifier categories and a feed timestamp becomes a month`() {
        val main = listOf(cat("break_enter", "break-ins", 90, 0.6), cat("bike", "bike thefts", 12, 0.0, included = false))
        val v = SafetyUiLogic.view(classified(CrimeLabel.HIGH, "Moss Park", main))!!
        assertEquals(2, v.figures.size)
        assertEquals("90 reports from Nov 2025 to Oct 2026", SafetyUiLogic.countsLine(v.figures[0], v.periodPhrase))
        assertFalse(v.figures[1].included)
        assertEquals("Nov 2026", SafetyUiLogic.monthYear("2026-11-28T05:00:00.000Z"))
        assertEquals("", SafetyUiLogic.monthYear("toronto-crime"))
    }
}
