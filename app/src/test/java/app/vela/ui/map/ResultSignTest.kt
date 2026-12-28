package app.vela.ui.map

import app.vela.core.data.google.parse.ResultMark
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ResultSignTest {
    @Test fun everySignHasAGlyph() = assertTrue(ResultMark.allSigns.filterNot { PoiIcons.hasSign(it) }.toString(), ResultMark.allSigns.all { PoiIcons.hasSign(it) })

    @Test fun thePinCarriesTheReplysSign() {
        assertEquals("vela-res-doctor", PoiIcons.resultIconKey("Family Practice", "Doctor", 4.5, sign = "doctor"))
        assertEquals("vela-res-default", PoiIcons.resultIconKey("Community Health Center", "Medical clinic", null))
        assertEquals("vela-resb-cafe-45", PoiIcons.resultIconKey("Corner Coffee", "Coffee shop", 4.5, sign = "cafe"))
    }
}
