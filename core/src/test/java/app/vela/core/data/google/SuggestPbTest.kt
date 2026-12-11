package app.vela.core.data.google

import app.vela.core.config.Calibration
import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SuggestPbTest {
    private val at = LatLng(38.5449, -121.7405)

    @Test fun theCursorIsAtTheEndOfTheText() {
        val pb = SuggestPb.build(Calibration.DEFAULT_SUGGEST_PB, "davis olive garden", at, "2000.0", 412, 915)
        assertTrue(pb, pb.startsWith("!2i18!4m12!1m3!1d2000.0!2d-121.7405!3d38.5449!"))
        assertTrue(pb, "!3m2!1i412!2i915!" in pb)
    }

    @Test fun anOldTemplateWithAFixedCursorGetsTheLength() {
        val pb = SuggestPb.build("!2i5!4m12!1m3!1d{SPAN}!2d{LNG}!3d{LAT}!2m3!1f0!2f0!3f0!3m2!1i{W}!2i{H}", "olive garden", at, "3000.0", 412, 915)
        assertEquals("!2i12!4m12!1m3!1d3000.0!2d-121.7405!3d38.5449!2m3!1f0!2f0!3f0!3m2!1i412!2i915", pb)
    }

    @Test fun onlyTheLeadingFieldIsTheCursor() {
        // A template with no leading cursor field is left as written; the window's !2i stays.
        val pb = SuggestPb.build("!4m3!1d{SPAN}!3m2!1i{W}!2i{H}", "olive garden", at, "3000.0", 412, 915)
        assertEquals("!4m3!1d3000.0!3m2!1i412!2i915", pb)
    }

    @Test fun theLengthIsCountedAsABrowserCountsIt() {
        // UTF-16 units: an emoji is two, an accented letter one.
        assertTrue(SuggestPb.build("!2i{CURSOR}", "café", at, "1", 1, 1) == "!2i4")
        assertTrue(SuggestPb.build("!2i{CURSOR}", "pizza 🍕", at, "1", 1, 1) == "!2i8")
    }
}
