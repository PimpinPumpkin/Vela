package app.vela.ui.place

import app.vela.core.inspect.InspectionEntry
import app.vela.core.inspect.InspectionRecord
import app.vela.core.inspect.InspectionStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class InspectionIconTest {
    @Test fun eachStatusHasItsOwnShape() {
        assertEquals(InspectionGlyph.PAIR, inspectionGlyph(InspectionStatus.PASS))
        assertEquals(InspectionGlyph.PAIR_WARN, inspectionGlyph(InspectionStatus.CONDITIONAL))
        assertEquals(InspectionGlyph.CROSSED, inspectionGlyph(InspectionStatus.FAIL))
        assertEquals(InspectionGlyph.CLOSED, inspectionGlyph(InspectionStatus.CLOSED))
        assertEquals(InspectionGlyph.PAIR_PLAIN, inspectionGlyph(null))
        // red is shared by fail and closed, so the shape must differ
        assertNotEquals(inspectionGlyph(InspectionStatus.FAIL), inspectionGlyph(InspectionStatus.CLOSED))
    }

    @Test fun googleTonesDarkAndLight() {
        assertEquals(0xFF81C995.toInt(), inspectionArgb(InspectionStatus.PASS, true))
        assertEquals(0xFF188038.toInt(), inspectionArgb(InspectionStatus.PASS, false))
        assertEquals(0xFFFDD663.toInt(), inspectionArgb(InspectionStatus.CONDITIONAL, true))
        assertEquals(0xFFE37400.toInt(), inspectionArgb(InspectionStatus.CONDITIONAL, false))
        assertEquals(0xFFF28B82.toInt(), inspectionArgb(InspectionStatus.FAIL, true))
        assertEquals(0xFFD93025.toInt(), inspectionArgb(InspectionStatus.CLOSED, false))
        assertEquals(0xFF9AA0A6.toInt(), inspectionArgb(null, true))
        assertEquals(0xFF5F6368.toInt(), inspectionArgb(null, false))
    }

    private fun rec(kind: String, status: InspectionStatus, headline: String) = InspectionRecord(
        "Authority", status, headline, headline, null, "2026-11-02", listOf(InspectionEntry("2026-11-02", headline, status, null)), null, null, kind,
    )

    @Test fun theTwoListKindsHaveTheirOwnIconsAndTitles() {
        val closed = rec("CLOSED_BY_ORDER", InspectionStatus.CLOSED, "Closed by order on 2026-11-02")
        assertEquals(InspectionGlyph.CLOSED, recordGlyph(closed))
        assertEquals("Closed by order", FoodInspectionLogic.title(closed))
        val reopened = rec("CLOSED_BY_ORDER", InspectionStatus.FAIL, "Closed by order on 2026-01-02, reopened 2026-02-01")
        assertEquals(InspectionGlyph.CLOSED, recordGlyph(reopened))
        assertEquals("Closed by order (reopened)", FoodInspectionLogic.title(reopened))
        val cert = rec("CERTIFIED", InspectionStatus.PASS, "Hygiene grade: Excellent")
        assertEquals(InspectionGlyph.PAIR_CERT, recordGlyph(cert))
        assertEquals("Hygiene grade: Excellent", FoodInspectionLogic.title(cert))
        assertEquals("Authority · Nov 2026", FoodInspectionLogic.secondLine(cert))
        // a plain result keeps the status shapes
        assertEquals(InspectionGlyph.CROSSED, recordGlyph(rec("RESULT", InspectionStatus.FAIL, "Grade C")))
        assertNotEquals(InspectionGlyph.PAIR, recordGlyph(cert))
    }
}
