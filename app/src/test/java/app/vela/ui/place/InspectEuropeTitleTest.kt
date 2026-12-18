package app.vela.ui.place

import app.vela.core.inspect.InspectionEntry
import app.vela.core.inspect.InspectionRecord
import app.vela.core.inspect.InspectionStatus
import org.junit.Assert.assertEquals
import org.junit.Test

/** Titles of the closure-order rows of the European lists (sp-foodeurope-1202): lifted, past with no end date, and still closed. */
class InspectEuropeTitleTest {
    private fun rec(status: InspectionStatus?, headline: String, kind: String = "CLOSED_BY_ORDER") = InspectionRecord(
        "Authority", status, headline, headline, null, "2026-11-02", listOf(InspectionEntry("2026-11-02", headline, status, null)), null, null, kind,
    )

    @Test fun anOrderThatWasLiftedSaysSo() {
        assertEquals("Closure order served (lifted)", FoodInspectionLogic.title(rec(InspectionStatus.FAIL, "Closure order served on 2026-11-19, lifted on 2026-11-24")))
    }

    @Test fun anOldOrderWithNoEndDateMakesNoClaimAboutTheShopNow() {
        assertEquals("Closure order served", FoodInspectionLogic.title(rec(InspectionStatus.FAIL, "Closure order served on 2026-06-28")))
    }

    @Test fun anOrderInForceIsPlainAndAPublicationKeepsItsHeadline() {
        assertEquals("Closure order served", FoodInspectionLogic.title(rec(InspectionStatus.CLOSED, "Closure order served on 2026-11-26")))
        assertEquals("Published under section 40 LFGB on 2026-12-01", FoodInspectionLogic.title(rec(null, "Published under section 40 LFGB on 2026-12-01", "PENALTY")))
        assertEquals(InspectionGlyph.PAIR_PLAIN, recordGlyph(rec(null, "Published under section 40 LFGB on 2026-12-01", "PENALTY")))
    }
}
